// Pilot starts one instance per active route. Configuration is private to
// stdin. Closing that pipe (including Android killing the app) stops the relay.
package main

import (
	"bufio"
	"context"
	"crypto/subtle"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"time"
)

type node struct {
	Type, Server, SNI, Password, Obfs, ObfsPassword string
	Port                                            int
	ALPN                                            []string
}

type dialer interface {
	Dial(ctx context.Context, target string) (net.Conn, error)
	Close() error
}

type relay struct {
	authorization string
	outbound      dialer
}

func (r relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	if subtle.ConstantTimeCompare([]byte(req.Header.Get("Proxy-Authorization")), []byte(r.authorization)) != 1 {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	host, port, err := net.SplitHostPort(req.Host)
	if req.Method != http.MethodConnect || err != nil || port != "443" || len(host) > 253 ||
		!strings.Contains(host, ".") || strings.ContainsAny(host, " /\\:@%") || net.ParseIP(host) != nil {
		w.WriteHeader(http.StatusBadRequest)
		return
	}
	ctx, cancel := context.WithTimeout(req.Context(), 12*time.Second)
	defer cancel()
	remote, err := r.outbound.Dial(ctx, req.Host)
	if err != nil {
		w.WriteHeader(http.StatusBadGateway)
		return
	}
	defer remote.Close()
	local, rw, err := w.(http.Hijacker).Hijack()
	if err != nil {
		return
	}
	defer local.Close()
	if _, err := io.WriteString(local, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		return
	}
	// A peer closing either half must unblock the other copy, even if the
	// upstream protocol does not implement CloseWrite.
	go func() {
		io.Copy(remote, rw.Reader)
		local.Close()
		remote.Close()
	}()
	io.Copy(local, remote)
}

func main() {
	input := bufio.NewReader(io.LimitReader(os.Stdin, 65536))
	line, err := input.ReadBytes('\n')
	var config struct {
		Node          node
		Authorization string
	}
	if err != nil || json.Unmarshal(line, &config) != nil || len(config.Authorization) < 32 {
		return
	}
	out, err := newDialer(config.Node)
	if err != nil {
		return
	}
	defer out.Close()
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return
	}
	defer listener.Close()
	server := &http.Server{
		Handler:           relay{config.Authorization, out},
		ReadHeaderTimeout: 5 * time.Second,
		MaxHeaderBytes:    4096,
	}
	go func() {
		io.Copy(io.Discard, input)
		server.Close()
	}()
	fmt.Println(listener.Addr().(*net.TCPAddr).Port)
	server.Serve(listener)
}
