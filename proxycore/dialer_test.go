package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"io"
	"net"
	"net/http/httptest"
	"net/netip"
	"testing"
	"time"

	anytls "github.com/anytls/sing-anytls"
	"github.com/anytls/sing-anytls/padding"
	hy "github.com/apernet/hysteria/core/v2/client"
	"github.com/apernet/hysteria/core/v2/server"
	"github.com/apernet/hysteria/extras/v2/obfs"
	"github.com/sagernet/sing/common/logger"
	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/network"
)

func TestProxyNodeAddresses(t *testing.T) {
	for _, ip := range []string{"127.0.0.1", "::ffff:127.0.0.1", "10.1.1.1", "192.168.0.1",
		"172.20.0.1", "100.64.0.1", "169.254.169.254", "0.0.0.0", "224.1.1.1", "fd00::1", "::1", "fe80::1"} {
		if publicNodeIP(netip.MustParseAddr(ip)) {
			t.Errorf("accepted restricted address %q", ip)
		}
	}
	for _, ip := range []string{"198.18.0.1", "192.0.2.1", "2001:db8::1"} {
		if !publicNodeIP(netip.MustParseAddr(ip)) {
			t.Errorf("rejected address %q", ip)
		}
	}
}

const testTarget = "media.invalid:443"

func TestDialerRejectsLocalNodesAndCanceledCalls(t *testing.T) {
	for _, proto := range []string{"anytls", "hysteria2"} {
		d, err := newDialer(node{Type: proto, Server: "127.0.0.1", Port: 443, Password: "example"})
		if err != nil {
			t.Fatal(err)
		}
		ctx, cancel := context.WithCancel(t.Context())
		cancel()
		if _, err := d.Dial(ctx, testTarget); !errors.Is(err, context.Canceled) {
			t.Errorf("%s ignored cancellation: %v", proto, err)
		}
		if _, err := d.Dial(t.Context(), testTarget); !errors.Is(err, errNode) {
			t.Errorf("%s allowed a loopback dial: %v", proto, err)
		}
		d.Close()
		if _, err := d.Dial(t.Context(), testTarget); err == nil {
			t.Errorf("%s accepted a new stream after close", proto)
		}
	}
}

func testCerts() ([]tls.Certificate, *x509.CertPool) {
	ts := httptest.NewTLSServer(nil)
	defer ts.Close()
	roots := x509.NewCertPool()
	roots.AddCert(ts.Certificate())
	return ts.TLS.Certificates, roots
}

// Both local test servers return the destination name verbatim without DNS
// or making an outbound connection.
type reflectTarget struct{ server.Outbound }

func (reflectTarget) NewConnectionEx(_ context.Context, c net.Conn, _, dst metadata.Socksaddr, _ network.CloseHandlerFunc) {
	defer c.Close()
	io.WriteString(c, dst.String())
}

func (reflectTarget) Authenticate(_ net.Addr, password string, _ uint64) (bool, string) {
	return password == "example", "test"
}

func (reflectTarget) TCP(_ *server.RequestInfo, target string) (net.Conn, error) {
	local, remote := net.Pipe()
	go func() {
		defer remote.Close()
		io.WriteString(remote, target)
	}()
	return local, nil
}

func checkDestination(t *testing.T, c net.Conn) {
	t.Helper()
	defer c.Close()
	c.SetDeadline(time.Now().Add(3 * time.Second))
	got := make([]byte, len(testTarget))
	if _, err := io.ReadFull(c, got); err != nil || string(got) != testTarget {
		t.Fatalf("returned destination %q: %v", got, err)
	}
}

func TestAnyTLSOverLocalTLS(t *testing.T) {
	certs, roots := testCerts()
	service, err := anytls.NewService(anytls.ServiceConfig{
		Users:         []anytls.User{{Name: "test", Password: "example"}},
		PaddingScheme: padding.DefaultPaddingScheme, Handler: reflectTarget{}, Logger: logger.NOP(),
	})
	if err != nil {
		t.Fatal(err)
	}
	ln, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: certs})
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		if c, err := ln.Accept(); err == nil {
			defer c.Close()
			service.NewConnection(t.Context(), c, metadata.Socksaddr{}, nil)
		}
	}()
	td := tls.Dialer{Config: &tls.Config{ServerName: "example.com", RootCAs: roots}}
	d, err := newAnyTLS("example", func(ctx context.Context) (net.Conn, error) {
		return td.DialContext(ctx, "tcp", ln.Addr().String())
	})
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 3*time.Second)
	defer cancel()
	stream, err := d.Dial(ctx, testTarget)
	if err != nil {
		t.Fatal(err)
	}
	checkDestination(t, stream)
}

func TestHysteria2OverLocalQUIC(t *testing.T) {
	certs, roots := testCerts()
	n := node{Password: "example", Obfs: "salamander", ObfsPassword: "test-key"}
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	conn, err := obfs.WrapPacketConnSalamander(pc, []byte(n.ObfsPassword))
	if err != nil {
		t.Fatal(err)
	}
	s, err := server.NewServer(&server.Config{
		Conn: conn, TLSConfig: server.TLSConfig{Certificates: certs}, DisableUDP: true,
		Authenticator: reflectTarget{}, Outbound: reflectTarget{},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	go s.Serve()
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	addr := pc.LocalAddr().(*net.UDPAddr)
	if c, err := openHy(ctx, addr, n, hy.TLSConfig{ServerName: "wrong.invalid", RootCAs: roots}); err == nil {
		c.Close()
		t.Fatal("accepted incorrect server certificate")
	}
	client, err := openHy(ctx, addr, n, hy.TLSConfig{ServerName: "example.com", RootCAs: roots})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	stream, err := client.TCP(testTarget)
	if err != nil {
		t.Fatal(err)
	}
	checkDestination(t, stream)
}
