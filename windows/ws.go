package main

// WebSocket client tối thiểu (chỉ thư viện chuẩn): handshake HTTP Upgrade
// qua TLS, gửi frame có masking, nhận frame lớn/chia mảnh, ping->pong, close.

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"
)

const (
	opContinuation = 0x0
	opText         = 0x1
	opBinary       = 0x2
	opClose        = 0x8
	opPing         = 0x9
	opPong         = 0xA
)

type wsConn struct {
	conn net.Conn
	r    *bufio.Reader
	wmu  sync.Mutex
}

type wsMessage struct {
	opcode  int
	payload []byte
}

// dialWS kết nối wss://host/path?query và thực hiện handshake nâng cấp.
func dialWS(host, pathQuery string) (*wsConn, error) {
	d := &net.Dialer{Timeout: 15 * time.Second}
	raw, err := tls.DialWithDialer(d, "tcp", host+":443", &tls.Config{
		ServerName: host,
		MinVersion: tls.VersionTLS12,
	})
	if err != nil {
		return nil, err
	}
	keyBytes := make([]byte, 16)
	if _, err := rand.Read(keyBytes); err != nil {
		raw.Close()
		return nil, err
	}
	key := base64.StdEncoding.EncodeToString(keyBytes)
	req := "GET " + pathQuery + " HTTP/1.1\r\n" +
		"Host: " + host + "\r\n" +
		"Upgrade: websocket\r\n" +
		"Connection: Upgrade\r\n" +
		"Sec-WebSocket-Key: " + key + "\r\n" +
		"Sec-WebSocket-Version: 13\r\n" +
		"\r\n"
	raw.SetDeadline(time.Now().Add(15 * time.Second))
	if _, err := io.WriteString(raw, req); err != nil {
		raw.Close()
		return nil, err
	}
	br := bufio.NewReader(raw)
	status, err := br.ReadString('\n')
	if err != nil {
		raw.Close()
		return nil, err
	}
	if !strings.Contains(status, "101") {
		raw.Close()
		return nil, fmt.Errorf("máy chủ từ chối nâng cấp WebSocket: %s", strings.TrimSpace(status))
	}
	// Đọc hết phần header còn lại.
	for {
		line, err := br.ReadString('\n')
		if err != nil {
			raw.Close()
			return nil, err
		}
		if line == "\r\n" || line == "\n" {
			break
		}
	}
	raw.SetDeadline(time.Time{})
	return &wsConn{conn: raw, r: br}, nil
}

// writeFrame gửi một frame (client bắt buộc masking theo RFC 6455).
func (c *wsConn) writeFrame(opcode int, payload []byte) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()

	var mask [4]byte
	if _, err := rand.Read(mask[:]); err != nil {
		return err
	}
	var hdr bytes.Buffer
	hdr.WriteByte(0x80 | byte(opcode)) // FIN + opcode
	n := len(payload)
	switch {
	case n < 126:
		hdr.WriteByte(0x80 | byte(n))
	case n <= 0xFFFF:
		hdr.WriteByte(0x80 | 126)
		var b [2]byte
		binary.BigEndian.PutUint16(b[:], uint16(n))
		hdr.Write(b[:])
	default:
		hdr.WriteByte(0x80 | 127)
		var b [8]byte
		binary.BigEndian.PutUint64(b[:], uint64(n))
		hdr.Write(b[:])
	}
	hdr.Write(mask[:])

	masked := make([]byte, n)
	for i := 0; i < n; i++ {
		masked[i] = payload[i] ^ mask[i%4]
	}
	c.conn.SetWriteDeadline(time.Now().Add(30 * time.Second))
	if _, err := c.conn.Write(hdr.Bytes()); err != nil {
		return err
	}
	if n > 0 {
		if _, err := c.conn.Write(masked); err != nil {
			return err
		}
	}
	return nil
}

func (c *wsConn) writeText(s string) error  { return c.writeFrame(opText, []byte(s)) }
func (c *wsConn) writeBinary(b []byte) error { return c.writeFrame(opBinary, b) }
func (c *wsConn) close() {
	_ = c.writeFrame(opClose, nil)
	c.conn.Close()
}

// readFrame đọc một frame thô; trả về fin, opcode, payload.
func (c *wsConn) readFrame() (bool, int, []byte, error) {
	var h [2]byte
	if _, err := io.ReadFull(c.r, h[:]); err != nil {
		return false, 0, nil, err
	}
	fin := h[0]&0x80 != 0
	opcode := int(h[0] & 0x0F)
	masked := h[1]&0x80 != 0
	length := uint64(h[1] & 0x7F)
	switch length {
	case 126:
		var b [2]byte
		if _, err := io.ReadFull(c.r, b[:]); err != nil {
			return false, 0, nil, err
		}
		length = uint64(binary.BigEndian.Uint16(b[:]))
	case 127:
		var b [8]byte
		if _, err := io.ReadFull(c.r, b[:]); err != nil {
			return false, 0, nil, err
		}
		length = binary.BigEndian.Uint64(b[:])
	}
	if length > 64<<20 { // chặn frame bất thường > 64MB
		return false, 0, nil, errors.New("frame quá lớn")
	}
	var mask [4]byte
	if masked {
		if _, err := io.ReadFull(c.r, mask[:]); err != nil {
			return false, 0, nil, err
		}
	}
	payload := make([]byte, length)
	if length > 0 {
		if _, err := io.ReadFull(c.r, payload); err != nil {
			return false, 0, nil, err
		}
	}
	if masked {
		for i := range payload {
			payload[i] ^= mask[i%4]
		}
	}
	return fin, opcode, payload, nil
}

// readMessage đọc một message hoàn chỉnh (ghép các mảnh continuation),
// tự trả pong cho ping. Trả lỗi khi nhận close hoặc rớt kết nối.
func (c *wsConn) readMessage() (wsMessage, error) {
	var buf []byte
	msgOpcode := -1
	for {
		fin, opcode, payload, err := c.readFrame()
		if err != nil {
			return wsMessage{}, err
		}
		switch opcode {
		case opPing:
			_ = c.writeFrame(opPong, payload)
		case opPong:
			// bỏ qua
		case opClose:
			return wsMessage{}, errors.New("phía kia đã đóng kết nối")
		case opText, opBinary:
			if msgOpcode != -1 {
				return wsMessage{}, errors.New("frame dữ liệu mới khi message cũ chưa xong")
			}
			msgOpcode = opcode
			buf = append(buf, payload...)
			if fin {
				return wsMessage{opcode: msgOpcode, payload: buf}, nil
			}
		case opContinuation:
			if msgOpcode == -1 {
				return wsMessage{}, errors.New("frame continuation không có message mở đầu")
			}
			buf = append(buf, payload...)
			if fin {
				return wsMessage{opcode: msgOpcode, payload: buf}, nil
			}
		default:
			return wsMessage{}, fmt.Errorf("opcode lạ: %d", opcode)
		}
	}
}
