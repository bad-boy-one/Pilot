package main

import (
	"context"
	"io"
	"net"
	"net/http/httptest"
	"testing"
	"time"
)

type stubDial func(context.Context, string) (net.Conn, error)

func (f stubDial) Dial(ctx context.Context, addr string) (net.Conn, error) { return f(ctx, addr) }
func (f stubDial) Close() error                                            { return nil }

func TestRelayRejectsRequestsBeforeDial(t *testing.T) {
	for _, tc := range []struct {
		method, host, auth string
		status, dials      int
	}{
		{"CONNECT", "media.invalid:443", "", 403, 0},
		{"CONNECT", "media.invalid:443", "wrong", 403, 0},
		{"GET", "media.invalid:443", "test", 400, 0},
		{"CONNECT", "media.invalid:80", "test", 400, 0},
		{"CONNECT", "127.0.0.1:443", "test", 400, 0},
		{"CONNECT", "localhost:443", "test", 400, 0},
		{"CONNECT", "media.invalid:443", "test", 502, 1},
	} {
		calls := 0
		handler := relay{"test", stubDial(func(context.Context, string) (net.Conn, error) {
			calls++
			return nil, net.ErrClosed
		})}
		req := httptest.NewRequest(tc.method, "/", nil)
		req.Host = tc.host
		req.Header.Set("Proxy-Authorization", tc.auth)
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, req)
		if w.Code != tc.status || calls != tc.dials {
			t.Errorf("%+v: status=%d dials=%d", tc, w.Code, calls)
		}
	}
}

func TestRelayForwardsBufferedDataInBothDirections(t *testing.T) {
	handler := relay{"test", stubDial(func(_ context.Context, target string) (net.Conn, error) {
		client, peer := net.Pipe()
		go func() {
			defer peer.Close()
			peer.SetDeadline(time.Now().Add(3 * time.Second))
			payload := make([]byte, 4)
			if _, err := io.ReadFull(peer, payload); err == nil {
				io.WriteString(peer, target+" "+string(payload))
			}
		}()
		return client, nil
	})}
	s := httptest.NewServer(handler)
	defer s.Close()
	conn, err := net.DialTimeout("tcp", s.Listener.Addr().String(), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(3 * time.Second))
	// Send payload in the same write as CONNECT to exercise Hijack's buffered reader.
	_, err = io.WriteString(conn, "CONNECT media.invalid:443 HTTP/1.1\r\nHost: media.invalid:443\r\nProxy-Authorization: test\r\n\r\nping")
	if err != nil {
		t.Fatal(err)
	}
	reply, err := io.ReadAll(conn)
	if err != nil || string(reply) != "HTTP/1.1 200 Connection Established\r\n\r\nmedia.invalid:443 ping" {
		t.Fatalf("proxy reply %q: %v", reply, err)
	}
}
