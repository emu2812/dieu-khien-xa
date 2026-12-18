package main

// WebSocket client tối thiểu (chỉ thư viện chuẩn): handshake HTTP Upgrade
// qua TLS, gửi frame có masking, nhận frame lớn/chia mảnh, ping->pong, close.

import (
	"bufio"
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"sync/atomic"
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
	// Mã hóa đầu-cuối v8: khóa suy từ mã+mật khẩu, chỉ bật khi phía kia
	// gửi {"t":"enc-on"}; trước đó giữ nguyên tương thích bản cũ.
	gcm      cipher.AEAD
	encOn    atomic.Bool
	encDrops atomic.Int64
}

// setEncCredentials suy khóa AES-256-GCM: SHA-256("dkx1:"+code+":"+pass).
func (c *wsConn) setEncCredentials(code, pass string) {
	key := sha256.Sum256([]byte("dkx1:" + code + ":" + pass))
	block, err := aes.NewCipher(key[:])
	if err != nil {
		return
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return
	}
	c.gcm = gcm
}

// seal bọc một payload: nonce12 ngẫu nhiên + ciphertext (kèm thẻ xác thực GCM).
func (c *wsConn) seal(plain []byte) ([]byte, error) {
	nonce := make([]byte, c.gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return c.gcm.Seal(nonce, nonce, plain, nil), nil
}

func (c *wsConn) open(sealed []byte) ([]byte, error) {
	if c.gcm == nil || len(sealed) < c.gcm.NonceSize() {
		return nil, errors.New("tin mã hóa không hợp lệ")
	}
	nonce := sealed[:c.gcm.NonceSize()]
	return c.gcm.Open(nil, nonce, sealed[c.gcm.NonceSize():], nil)
}

// noteEncDrop ghi nhận tin mã hóa giải không được (sai khóa/hỏng): bỏ tin,
// không giết phiên, chỉ in cảnh báo thưa để tránh ngập nhật ký.
func (c *wsConn) noteEncDrop(err error) {
	n := c.encDrops.Add(1)
	if n == 1 || n%100 == 0 {
		fmt.Printf("Cảnh báo mã hóa: bỏ qua tin không giải mã được (%v), tổng %d tin.\n", err, n)
		logSession("Bỏ tin mã hóa không giải được: %v (tổng %d)", err, n)
	}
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

// writeText gửi tin text; khi mã hóa đã bật, bọc thành {"t":"enc","d":base64}.
func (c *wsConn) writeText(s string) error {
	if c.encOn.Load() && c.gcm != nil {
		sealed, err := c.seal([]byte(s))
		if err != nil {
			return err
		}
		wrapped, _ := json.Marshal(map[string]string{
			"t": "enc", "d": base64.StdEncoding.EncodeToString(sealed),
		})
		return c.writeFrame(opText, wrapped)
	}
	return c.writeFrame(opText, []byte(s))
}

// writeTextPlain gửi tin text dạng thường, không bọc mã hóa kể cả khi
// mã hóa đầu-cuối đang bật. Dùng cho tin gửi máy chủ xử lý (v9: invite,
// history — máy chủ chặn lại, không relay, nên phải đọc được nội dung).
func (c *wsConn) writeTextPlain(s string) error {
	return c.writeFrame(opText, []byte(s))
}

// writeBinary gửi tin binary; khi mã hóa đã bật, bọc thành 0xEE+nonce+ciphertext.
func (c *wsConn) writeBinary(b []byte) error {
	if c.encOn.Load() && c.gcm != nil {
		sealed, err := c.seal(b)
		if err != nil {
			return err
		}
		payload := make([]byte, 1+len(sealed))
		payload[0] = 0xEE
		copy(payload[1:], sealed)
		return c.writeFrame(opBinary, payload)
	}
	return c.writeFrame(opBinary, b)
}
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

// readMessage đọc một message hoàn chỉnh và gỡ lớp mã hóa v8 nếu có:
// text {"t":"enc"} -> JSON gốc, binary 0xEE -> payload gốc. Tin
// {"t":"enc-on"} bật mã hóa cho mọi tin gửi sau đó. Tin máy chủ
// (peer/err/pong) không mã hóa vẫn qua như thường.
func (c *wsConn) readMessage() (wsMessage, error) {
	for {
		msg, err := c.readRawMessage()
		if err != nil {
			return msg, err
		}
		if msg.opcode == opBinary && len(msg.payload) > 0 && msg.payload[0] == 0xEE {
			plain, err := c.open(msg.payload[1:])
			if err != nil {
				c.noteEncDrop(err)
				continue
			}
			return wsMessage{opcode: opBinary, payload: plain}, nil
		}
		if msg.opcode == opText {
			var head struct {
				T string `json:"t"`
				D string `json:"d"`
			}
			if json.Unmarshal(msg.payload, &head) == nil {
				switch head.T {
				case "enc-on":
					c.encOn.Store(true)
					return msg, nil
				case "enc":
					sealed, err := base64.StdEncoding.DecodeString(head.D)
					if err == nil {
						var plain []byte
						plain, err = c.open(sealed)
						if err == nil {
							return wsMessage{opcode: opText, payload: plain}, nil
						}
					}
					c.noteEncDrop(err)
					continue
				}
			}
		}
		return msg, nil
	}
}

// readRawMessage đọc một message hoàn chỉnh (ghép các mảnh continuation),
// tự trả pong cho ping. Trả lỗi khi nhận close hoặc rớt kết nối.
func (c *wsConn) readRawMessage() (wsMessage, error) {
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
