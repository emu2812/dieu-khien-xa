// Điều Khiển Xa — bản Windows: máy tính cho điện thoại/máy khác điều khiển từ xa.
// Mở chương trình là hiện mã kết nối + mật khẩu, chờ phía kia nhập vào để vào xem
// màn hình và điều khiển chuột/phím. Nhấn Ctrl+C để dừng.
package main

import (
	"bytes"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"hash/fnv"
	"image/jpeg"
	"math/big"
	"os"
	"os/signal"
	"sync/atomic"
	"time"
)

const (
	serverHost = "dieu-khien-xa.nguyenhailinh140101.workers.dev"
	maxWidth   = 1600
	jpegQuality = 60
	frameGap   = 84 * time.Millisecond // ~12 fps
)

type controlMsg struct {
	T  string  `json:"t"`
	X  float64 `json:"x"`
	Y  float64 `json:"y"`
	X1 float64 `json:"x1"`
	Y1 float64 `json:"y1"`
	X2 float64 `json:"x2"`
	Y2 float64 `json:"y2"`
	Ms int     `json:"ms"`
	B  string  `json:"b"`
	K  string  `json:"k"`
	S  string  `json:"s"`
	On bool    `json:"on"`
	M  string  `json:"m"`
}

func randomDigits(n int) string {
	out := make([]byte, n)
	for i := range out {
		v, err := rand.Int(rand.Reader, big.NewInt(10))
		if err != nil {
			v = big.NewInt(int64(time.Now().UnixNano() % 10))
		}
		out[i] = byte('0' + v.Int64())
	}
	return string(out)
}

func main() {
	initPlatform()

	code := randomDigits(6)
	pass := randomDigits(4)
	name, _ := os.Hostname()
	if name == "" {
		name = "May tinh Windows"
	}

	fmt.Println("==============================================")
	fmt.Println("  ĐIỀU KHIỂN XA — máy tính này đang chờ kết nối")
	fmt.Println("==============================================")
	fmt.Printf("  Mã kết nối: %s\n", code)
	fmt.Printf("  Mật khẩu:   %s\n", pass)
	fmt.Println("  Nhập mã và mật khẩu này trên điện thoại")
	fmt.Println("  hoặc máy tính kia để điều khiển máy này.")
	fmt.Println("  Nhấn Ctrl+C để dừng.")
	fmt.Println("----------------------------------------------")

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	go func() {
		<-stop
		fmt.Println("\nĐã dừng Điều Khiển Xa.")
		os.Exit(0)
	}()

	// Vòng lặp kết nối lại: giữ nguyên mã + mật khẩu suốt phiên chạy.
	backoff := 2 * time.Second
	for {
		err := runSession(code, pass, name)
		if err != nil {
			fmt.Printf("Mất kết nối (%v). Đang kết nối lại sau %s...\n", err, backoff)
		}
		time.Sleep(backoff)
		if backoff < 30*time.Second {
			backoff *= 2
		}
	}
}

// runSession chạy một phiên WebSocket tới khi rớt; trả lỗi để vòng ngoài nối lại.
func runSession(code, pass, name string) error {
	path := fmt.Sprintf("/ws?role=host&code=%s&pass=%s", code, pass)
	ws, err := dialWS(serverHost, path)
	if err != nil {
		return err
	}
	defer ws.conn.Close()
	fmt.Println("Đã kết nối máy chủ. Đang chờ kết nối...")

	var peerOn atomic.Bool
	done := make(chan error, 1)

	// Luồng nhận lệnh điều khiển.
	go func() {
		for {
			msg, err := ws.readMessage()
			if err != nil {
				done <- err
				return
			}
			if msg.opcode != opText {
				continue
			}
			var cm controlMsg
			if err := json.Unmarshal(msg.payload, &cm); err != nil {
				continue
			}
			switch cm.T {
			case "peer":
				if cm.On {
					peerOn.Store(true)
					fmt.Println("Có người đã kết nối vào máy này.")
					w, h := screenSize()
					info, _ := json.Marshal(map[string]any{
						"t": "info", "w": w, "h": h, "name": name, "kind": "pc",
					})
					_ = ws.writeText(string(info))
				} else {
					peerOn.Store(false)
					fmt.Println("Người điều khiển đã ngắt kết nối. Đang chờ kết nối...")
				}
			case "err":
				fmt.Println("Máy chủ báo lỗi:", cm.M)
			case "pong":
				// nhịp giữ kết nối, bỏ qua
			case "tap":
				doTap(cm.X, cm.Y)
			case "down":
				doDown(cm.X, cm.Y)
			case "move":
				doMove(cm.X, cm.Y)
			case "up":
				doUp(cm.X, cm.Y)
			case "swipe":
				go doSwipe(cm.X1, cm.Y1, cm.X2, cm.Y2, cm.Ms)
			case "btn":
				doButton(cm.B)
			case "key":
				doKey(cm.K)
			case "text":
				doText(cm.S)
			}
		}
	}()

	// Luồng ping giữ kết nối mỗi 20 giây.
	go func() {
		t := time.NewTicker(20 * time.Second)
		defer t.Stop()
		for range t.C {
			if err := ws.writeText(`{"t":"ping"}`); err != nil {
				return
			}
		}
	}()

	// Luồng gửi hình: tối đa ~12 fps, chỉ khi khung thay đổi đáng kể
	// hoặc tối thiểu 1 khung/giây để phía kia biết máy còn sống.
	var lastHash uint64
	var lastSent time.Time
	ticker := time.NewTicker(frameGap)
	defer ticker.Stop()
	for {
		select {
		case err := <-done:
			return err
		case <-ticker.C:
			if !peerOn.Load() {
				continue
			}
			img, err := captureScreen()
			if err != nil {
				continue
			}
			h := frameHash(img.Pix)
			now := time.Now()
			if h == lastHash && now.Sub(lastSent) < time.Second {
				continue
			}
			small := scaleDown(img, maxWidth)
			var buf bytes.Buffer
			if err := jpeg.Encode(&buf, small, &jpeg.Options{Quality: jpegQuality}); err != nil {
				continue
			}
			if err := ws.writeBinary(buf.Bytes()); err != nil {
				return err
			}
			lastHash = h
			lastSent = now
		}
	}
}

// frameHash lấy mẫu điểm ảnh rải khắp khung để phát hiện thay đổi nhanh, rẻ.
func frameHash(pix []byte) uint64 {
	h := fnv.New64a()
	step := len(pix) / 4096
	if step < 4 {
		step = 4
	}
	// Làm tròn step về bội số của 4 để luôn lấy đúng đầu một điểm ảnh.
	step = (step / 4) * 4
	var sample [4]byte
	for i := 0; i+3 < len(pix); i += step {
		copy(sample[:], pix[i:i+4])
		h.Write(sample[:])
	}
	return h.Sum64()
}
