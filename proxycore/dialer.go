package main

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"sync"
	"syscall"
	"time"

	anytls "github.com/anytls/sing-anytls"
	hy "github.com/apernet/hysteria/core/v2/client"
	hyerrors "github.com/apernet/hysteria/core/v2/errors"
	"github.com/apernet/hysteria/extras/v2/obfs"
	"github.com/sagernet/sing/common/logger"
	"github.com/sagernet/sing/common/metadata"
)

var errNode = errors.New("invalid proxy node")

// Check the actual remote address after DNS, without resolving the destination
// site locally. Leave 198.18.0.0/15 usable for system VPN DNS mappings.
func publicNodeIP(ip netip.Addr) bool {
	ip = ip.Unmap()
	return ip.IsGlobalUnicast() && !ip.IsPrivate() && ip.Zone() == "" &&
		!netip.MustParsePrefix("100.64.0.0/10").Contains(ip) &&
		!netip.MustParsePrefix("0.0.0.0/8").Contains(ip) &&
		!netip.MustParsePrefix("240.0.0.0/4").Contains(ip)
}

func checkNodeIP(_, address string, _ syscall.RawConn) error {
	addr, err := netip.ParseAddrPort(address)
	if err != nil || !publicNodeIP(addr.Addr()) {
		return errNode
	}
	return nil
}

func newDialer(n node) (dialer, error) {
	if n.Password == "" || n.Server == "" || n.Port < 1 || n.Port > 65535 {
		return nil, errNode
	}
	if n.SNI == "" {
		n.SNI = n.Server
	}
	switch n.Type {
	case "anytls":
		if n.Obfs != "" {
			return nil, errNode
		}
		server := net.JoinHostPort(n.Server, strconv.Itoa(n.Port))
		t := &tls.Dialer{
			NetDialer: &net.Dialer{Control: checkNodeIP, Timeout: 10 * time.Second},
			Config:    &tls.Config{ServerName: n.SNI, NextProtos: n.ALPN, MinVersion: tls.VersionTLS12},
		}
		return newAnyTLS(n.Password, func(ctx context.Context) (net.Conn, error) {
			return t.DialContext(ctx, "tcp", server)
		})
	case "hysteria2":
		if n.Obfs != "" && (n.Obfs != "salamander" || len(n.ObfsPassword) < 4) {
			return nil, errNode
		}
		ctx, cancel := context.WithCancel(context.Background())
		return &hyDialer{node: n, ctx: ctx, cancel: cancel}, nil
	default:
		return nil, errNode
	}
}

type anyDialer struct {
	*anytls.Client
	ctx    context.Context
	cancel context.CancelFunc
}

func newAnyTLS(password string, dial func(context.Context) (net.Conn, error)) (dialer, error) {
	ctx, cancel := context.WithCancel(context.Background())
	client, err := anytls.NewClient(ctx, anytls.ClientConfig{
		Password: password, DialOut: dial, Logger: logger.NOP(),
	})
	if err != nil {
		cancel()
		return nil, err
	}
	return &anyDialer{client, ctx, cancel}, nil
}

func (d *anyDialer) Dial(ctx context.Context, target string) (net.Conn, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stop := context.AfterFunc(d.ctx, cancel)
	defer stop()
	stream, err := d.CreateProxy(ctx, metadata.ParseSocksaddr(target))
	if err == nil && ctx.Err() != nil {
		stream.Close()
		return nil, ctx.Err()
	}
	return stream, err
}

func (d *anyDialer) Close() error {
	d.cancel()
	return d.Client.Close()
}

// Simultaneous CONNECTs share one QUIC handshake. Each waiter may time out
// independently, and closing the dialer cancels a pending handshake as well.
type hyDialer struct {
	node    node
	ctx     context.Context
	cancel  context.CancelFunc
	mu      sync.Mutex
	current *hySession
}

type hySession struct {
	ready  chan struct{}
	client hy.Client
	err    error
}

func (d *hyDialer) Dial(ctx context.Context, target string) (net.Conn, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	d.mu.Lock()
	if d.ctx.Err() != nil {
		d.mu.Unlock()
		return nil, net.ErrClosed
	}
	if d.current == nil {
		d.current = &hySession{ready: make(chan struct{})}
		go d.connect(d.current)
	}
	s := d.current
	d.mu.Unlock()
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-d.ctx.Done():
		return nil, net.ErrClosed
	case <-s.ready:
	}
	if s.err != nil {
		return nil, s.err
	}
	stream, err := s.client.TCP(target)
	if _, closed := err.(hyerrors.ClosedError); closed {
		d.discard(s)
	}
	return stream, err
}

func (d *hyDialer) connect(s *hySession) {
	defer close(s.ready)
	ctx, cancel := context.WithTimeout(d.ctx, 10*time.Second)
	defer cancel()
	s.client, s.err = connectHy(ctx, d.node)
	if s.err != nil || d.ctx.Err() != nil {
		d.discard(s)
	}
}

func (d *hyDialer) discard(s *hySession) {
	d.mu.Lock()
	if s != d.current {
		d.mu.Unlock()
		return
	}
	d.current = nil
	d.mu.Unlock()
	if s.client != nil {
		s.client.Close()
	}
}

func (d *hyDialer) Close() error {
	d.cancel()
	d.mu.Lock()
	s := d.current
	d.mu.Unlock()
	if s != nil {
		<-s.ready
		d.discard(s)
	}
	return nil
}

type packetFactory struct{ conn net.PacketConn }

func (f packetFactory) New(net.Addr) (net.PacketConn, error) { return f.conn, nil }

func connectHy(ctx context.Context, n node) (hy.Client, error) {
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", n.Server)
	if err != nil {
		return nil, err
	}
	for _, ip := range ips {
		if publicNodeIP(ip) {
			addr := net.UDPAddrFromAddrPort(netip.AddrPortFrom(ip.Unmap(), uint16(n.Port)))
			return openHy(ctx, addr, n, hy.TLSConfig{ServerName: n.SNI})
		}
	}
	return nil, errNode
}

func openHy(ctx context.Context, addr *net.UDPAddr, n node, cfg hy.TLSConfig) (hy.Client, error) {
	pc, err := net.ListenUDP("udp", nil)
	if err != nil {
		return nil, err
	}
	var conn net.PacketConn = pc
	if n.Obfs == "salamander" {
		conn, err = obfs.WrapPacketConnSalamander(pc, []byte(n.ObfsPassword))
		if err != nil {
			pc.Close()
			return nil, err
		}
	}
	// The library has no context parameter. Closing this socket interrupts
	// both QUIC setup and the HTTP/3 authentication exchange.
	stop := context.AfterFunc(ctx, func() { pc.Close() })
	client, _, err := hy.NewClient(&hy.Config{
		ServerAddr: addr, Auth: n.Password, TLSConfig: cfg,
		ConnFactory: packetFactory{conn}, QUICConfig: hy.QUICConfig{DisableChromeParrot: true},
		FastOpen: true, // defer the upstream TCP response to the first stream read
	})
	if !stop() {
		if client != nil {
			client.Close()
		}
		return nil, ctx.Err()
	}
	if err != nil {
		pc.Close()
	}
	return client, err
}
