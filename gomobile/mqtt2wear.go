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
	"net"
	"net/url"
	"strings"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"tailscale.com/tsnet"
)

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
	srv := &tsnet.Server{
		Dir:        stateDir,
		Hostname:   hostname,
		AuthKey:    authKey,
		ControlURL: controlURL,
		Logf:       func(string, ...any) {}, // tsnet is chatty; nothing here is surfaced to Android logcat usefully
	}
	defer srv.Close()

	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSeconds)*time.Second)
	defer cancel()

	if _, err := srv.Up(ctx); err != nil {
		return "", fmt.Errorf("tailscale: %w", err)
	}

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
