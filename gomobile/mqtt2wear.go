// Package mqtt2wear embeds Tailscale's userspace tsnet client (no VpnService,
// no system VPN permission -- Wear OS doesn't support VpnService at all) plus
// a Go MQTT client, so a Wear OS app can join the tailnet and read one
// retained MQTT value directly, with no phone involved.
//
// gomobile bind can only expose a limited surface across the Kotlin/Java
// boundary (basic types, strings, byte slices; no raw net.Conn/streaming), so
// the entire connect -> subscribe -> wait -> disconnect cycle has to live in
// this one Go function rather than being split across a Kotlin MQTT client
// driven by a bound "dial" primitive.
package mqtt2wear

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/url"
	"os"
	"strings"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

// InterfaceProvider lets the embedding Android app supply its own network
// interface list, bypassing Go's default netlink-based enumeration --
// confirmed on a real device that Android's SELinux policy denies regular
// (untrusted_app) processes a NETLINK_ROUTE socket at all
// (`tsnet.Up: tsnet: route ip+net: netlinkrib: permission denied`, matching
// `avc: denied { bind } ... tclass=netlink_route_socket` in logcat). This is
// a known, documented Android limitation for any app embedding tsnet, not
// specific to this one; Tailscale's own Android app works around it the
// same way (`tailscale-android/libtailscale/net.go`'s `getInterfaces`,
// calling back into a Java-side `GetInterfacesAsJson()`), which is the
// pattern this mirrors -- it's the only confirmed-working approach found.
//
// GetInterfaces must return a JSON array of objects:
//
//	{"name": string, "index": int, "mtu": int, "flags": int, "addrs": [string, ...]}
//
// where flags is a bitmask matching Go's net.Flags (Up=1, Broadcast=2,
// Loopback=4, PointToPoint=8, Multicast=16) and each addrs entry is a plain
// CIDR string (e.g. "192.168.1.5/24"), gathered via java.net.NetworkInterface
// on the Kotlin side -- which Android does permit, unlike raw netlink.
type InterfaceProvider interface {
	GetInterfaces() (string, error)
}

type jsonInterface struct {
	Name  string   `json:"name"`
	Index int      `json:"index"`
	MTU   int      `json:"mtu"`
	Flags uint32   `json:"flags"`
	Addrs []string `json:"addrs"`
}

func parseInterfacesJSON(raw string) ([]netmon.Interface, error) {
	var parsed []jsonInterface
	if err := json.Unmarshal([]byte(raw), &parsed); err != nil {
		return nil, fmt.Errorf("parsing interfaces JSON: %w", err)
	}
	result := make([]netmon.Interface, 0, len(parsed))
	for _, p := range parsed {
		altAddrs := make([]net.Addr, 0, len(p.Addrs))
		for _, cidr := range p.Addrs {
			ip, ipNet, err := net.ParseCIDR(cidr)
			if err != nil {
				continue
			}
			// netmon's own ForeachInterface only recognizes *net.IPNet and
			// *net.IPAddr via a type switch (no default case) when reading
			// back an Interface's Addrs() -- a from-scratch net.Addr type
			// (this code's own previous cidrAddr) satisfies the interface
			// but matches neither concrete type, so every address was
			// silently dropped there, every interface's prefix list came
			// back empty, and netmon.State computed HaveV4/HaveV6 as false
			// -- confirmed by reproducing this exact chain (empty prefix
			// list -> v4=false v6=false in the logged link state -> the
			// backend hanging in NeedsLogin forever with no AuthURL and no
			// error, identical to the real device) with a plain-Go,
			// non-Android InterfaceProvider on this same codebase. A real
			// *net.IPNet is the fix: its String() formats from whatever IP
			// is actually stored in it (here, the real host address
			// net.ParseCIDR already separated out, not the masked network
			// address), so it round-trips correctly and IS one of the two
			// types ForeachInterface handles.
			ones, bits := ipNet.Mask.Size()
			altAddrs = append(altAddrs, &net.IPNet{IP: ip, Mask: net.CIDRMask(ones, bits)})
		}
		result = append(result, netmon.Interface{
			// AltAddrs (set below) makes Interface.Addrs() return these
			// directly instead of falling through to the embedded
			// *net.Interface's own Addrs(), which would hit netlink again.
			Interface: &net.Interface{
				Index: p.Index,
				MTU:   p.MTU,
				Name:  p.Name,
				Flags: net.Flags(p.Flags),
			},
			AltAddrs: altAddrs,
		})
	}
	return result, nil
}

// RegisterInterfaceProvider wires an Android-supplied InterfaceProvider into
// tsnet's network monitor. Must be called before FetchValue (safe to call
// every time; it just replaces the same package-level hook).
func RegisterInterfaceProvider(p InterfaceProvider) {
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		raw, err := p.GetInterfaces()
		if err != nil {
			return nil, err
		}
		return parseInterfacesJSON(raw)
	})
}

// FetchValue joins the tailnet, connects to the given MQTT broker through
// that tailnet connection, subscribes to topic, waits for its retained
// message, and returns the parsed value.
//
// stateDir must be a writable, per-app-private directory that persists
// across calls -- tsnet stores the node's identity/keys there so repeat
// calls after the first don't need to re-authenticate, only reconnect.
//
// controlURL is the coordination server; empty uses Tailscale's own default
// (login.tailscale.com) -- set it for a self-hosted Headscale instance.
//
// RegisterInterfaceProvider must have been called at least once before this
// (see its own doc comment) -- without it, tsnet falls back to its default
// netlink-based interface enumeration, which Android denies.
func FetchValue(
	stateDir string,
	authKey string,
	controlURL string,
	hostname string,
	brokerHost string,
	brokerPort int,
	useTLS bool,
	topic string,
	username string,
	password string,
	jsonField string,
	timeoutSeconds int,
) (string, error) {
	// tailscale.com/logpolicy.LogsDir walks a list of OS-specific fallback
	// locations (systemd's STATE_DIRECTORY, /var/lib/tailscale,
	// os.UserCacheDir(), cwd, a temp dir) and panics outright
	// ("no safe place found to store log state") if none work -- confirmed on
	// a real device none of them do inside Android's app sandbox. TS_LOGS_DIR
	// is the one override LogsDir checks first; it just needs os.Stat to
	// succeed on an existing directory, so stateDir (already created by the
	// Android side) satisfies it with no extra plumbing.
	if err := os.Setenv("TS_LOGS_DIR", stateDir); err != nil {
		return "", fmt.Errorf("tailscale: setting TS_LOGS_DIR: %w", err)
	}

	srv := &tsnet.Server{
		Dir:        stateDir,
		Hostname:   hostname,
		AuthKey:    authKey,
		ControlURL: controlURL,
		// tsnet.go's tsLogf only ever forwards to s.Logf (never to Go's
		// default logger) -- a nil/no-op Logf silently discards every
		// internal subsystem's log line: control client, netcheck, DERP,
		// magicsock, wgengine. That is exactly the detail needed to tell
		// "auth key rejected" from "control server unreachable" from
		// "still registering, give it more time" apart when tsnet.Up times
		// out, none of which is visible from the few s.logf (not s.Logf)
		// call sites tsnet.go itself always logs regardless of this field
		// (confirmed by reading tsnet.go -- see this file's own doc comment
		// history). log.Printf reaches Android logcat the same way those
		// always-on lines already do (both ultimately write to Go's stderr,
		// which the app's logcat capture already shows under "GoLog").
		Logf: log.Printf,
	}
	defer srv.Close()

	// Joining the tailnet gets its own, more generous budget than
	// timeoutSeconds: tsnet's own comment on Up (tsnet.go) notes that even
	// with an AuthKey the backend briefly reports NeedsLogin while the
	// control-server round trip is still in flight, and on a fresh node
	// (first run, empty stateDir) that round trip -- new node key, DERP
	// handshake, auth-key registration with the control server -- measurably
	// takes longer than a caller-supplied MQTT timeout like the UI's 20s
	// default is meant to cover. A node that already joined once reconnects
	// far faster on later calls (stateDir persists the node identity), so
	// this budget mostly only matters the first time.
	upCtx, upCancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer upCancel()

	// A real device's attempt at this join sat completely silent for ~50s
	// between "control: client.Login(10)" and the eventual deadline-exceeded
	// error -- no further tsnet-internal log line at all, not even the
	// authRoutine's own unconditional first log statement (which runs before
	// any network I/O). Rather than trust that tsnet's internal logging will
	// surface whatever is actually happening, poll the backend's own status
	// directly (the same mechanism srv.Up itself watches) and log it
	// ourselves -- ground truth independent of whether some internal logf
	// plumbing has a gap we haven't found.
	pollCtx, pollCancel := context.WithCancel(upCtx)
	go func() {
		ticker := time.NewTicker(3 * time.Second)
		defer ticker.Stop()
		lc, err := srv.LocalClient()
		if err != nil {
			log.Printf("mqtt2wear: status-poll: LocalClient unavailable: %v", err)
			return
		}
		for {
			select {
			case <-pollCtx.Done():
				return
			case <-ticker.C:
				st, err := lc.Status(pollCtx)
				if err != nil {
					log.Printf("mqtt2wear: status-poll: %v", err)
					continue
				}
				log.Printf("mqtt2wear: status-poll: state=%v authURL=%q ips=%v",
					st.BackendState, st.AuthURL, st.TailscaleIPs)
			}
		}
	}()

	_, err := srv.Up(upCtx)
	pollCancel()
	if err != nil {
		return "", fmt.Errorf("tailscale: %w", err)
	}

	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSeconds)*time.Second)
	defer cancel()

	scheme := "tcp"
	if useTLS {
		scheme = "ssl"
	}

	opts := mqtt.NewClientOptions()
	opts.AddBroker(fmt.Sprintf("%s://%s:%d", scheme, brokerHost, brokerPort))
	opts.SetConnectTimeout(time.Duration(timeoutSeconds) * time.Second)
	opts.SetAutoReconnect(false)
	if username != "" {
		opts.SetUsername(username)
		opts.SetPassword(password)
	}
	// Replaces paho's own dial entirely -- including its own TLS wrapping,
	// which only happens inside the default dial function this replaces.
	// Dialing through srv (not the device's normal network) is the entire
	// point of this file.
	opts.SetCustomOpenConnectionFn(func(uri *url.URL, _ mqtt.ClientOptions) (net.Conn, error) {
		conn, err := srv.Dial(ctx, "tcp", uri.Host)
		if err != nil {
			return nil, err
		}
		if !useTLS {
			return conn, nil
		}
		tlsConn := tls.Client(conn, &tls.Config{ServerName: brokerHost})
		if err := tlsConn.HandshakeContext(ctx); err != nil {
			conn.Close()
			return nil, err
		}
		return tlsConn, nil
	})

	client := mqtt.NewClient(opts)
	connectToken := client.Connect()
	if !connectToken.WaitTimeout(time.Duration(timeoutSeconds) * time.Second) {
		return "", errors.New("mqtt: connect timed out")
	}
	if err := connectToken.Error(); err != nil {
		return "", fmt.Errorf("mqtt: %w", err)
	}
	defer client.Disconnect(250)

	resultCh := make(chan string, 1)
	subscribeToken := client.Subscribe(topic, 1, func(_ mqtt.Client, msg mqtt.Message) {
		select {
		case resultCh <- string(msg.Payload()):
		default:
		}
	})
	if !subscribeToken.WaitTimeout(time.Duration(timeoutSeconds) * time.Second) {
		return "", errors.New("mqtt: subscribe timed out")
	}
	if err := subscribeToken.Error(); err != nil {
		return "", fmt.Errorf("mqtt: %w", err)
	}

	select {
	case raw := <-resultCh:
		trimmed := strings.TrimSpace(raw)
		if jsonField == "" {
			return trimmed, nil
		}
		return extractJSONField(trimmed, jsonField)
	case <-ctx.Done():
		return "", fmt.Errorf("mqtt: no message received on %q within timeout -- is it retained?", topic)
	}
}

// extractJSONField resolves a dot-separated path (e.g. "battery.percent")
// into a flat or nested JSON object.
func extractJSONField(raw string, path string) (string, error) {
	var current any
	if err := json.Unmarshal([]byte(raw), &current); err != nil {
		return "", fmt.Errorf("json field path %q: payload is not valid JSON: %w", path, err)
	}
	for _, segment := range strings.Split(path, ".") {
		m, ok := current.(map[string]any)
		if !ok {
			return "", fmt.Errorf("json field path %q: not an object at %q", path, segment)
		}
		current, ok = m[segment]
		if !ok {
			return "", fmt.Errorf("json field path %q: missing key %q", path, segment)
		}
	}
	return fmt.Sprintf("%v", current), nil
}
