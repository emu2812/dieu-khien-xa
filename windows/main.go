// Điều Khiển Xa — bản Windows: máy tính cho điện thoại/máy khác điều khiển từ xa.
// Mở chương trình là hiện mã kết nối + mật khẩu, chờ phía kia nhập vào để vào xem
// màn hình và điều khiển chuột/phím. Nhấn Ctrl+C để dừng.
package main

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"image/jpeg"
	"math/big"
	"os"
	"os/signal"
	"strings"
	"sync"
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
	On   bool   `json:"on"`
	M    string `json:"m"`
	ID   string `json:"id"`
	Name string `json:"name"`
	Size int64  `json:"size"`
	OK   bool   `json:"ok"`
	Q    string `json:"q"`
	A    string `json:"a"`
	Ts   int64  `json:"ts"`
	I    int    `json:"i"`
	Have int64  `json:"have"`
	Offset int64 `json:"offset"`
	Path string `json:"path"`
	// v9 (đợt 4): peer kèm viewers/via; invite-link kèm token/url/exp;
	// history-result kèm items.
	Viewers int           `json:"viewers"`
	Via     string        `json:"via"`
	Token   string        `json:"token"`
	URL     string        `json:"url"`
	Exp     int64         `json:"exp"`
	Items   []historyItem `json:"items"`
}

// historyItem là một sự kiện lịch sử kết nối máy chủ trả (v9).
type historyItem struct {
	Ts      int64  `json:"ts"`
	Ev      string `json:"ev"`
	Viewers int    `json:"viewers"`
	Via     string `json:"via"`
}

// curViewers: số viewer hiện trong phòng theo tin peer gần nhất (v9),
// để help/khay hệ thống hiện được; 0 khi phòng trống.
var curViewers atomic.Int32

// viaText diễn giải đường vào của viewer thành tiếng Việt.
func viaText(via string) string {
	switch via {
	case "invite":
		return "bằng link mời một lần"
	case "direct":
		return "trực tiếp (mã + mật khẩu)"
	default:
		return "trực tiếp"
	}
}

// requestInvite xin máy chủ link hỗ trợ một lần (v9). Tin gửi dạng
// thường kể cả khi mã hóa đang bật vì máy chủ chặn lại xử lý, không
// relay; kết quả về qua tin invite-link ở luồng nhận.
func requestInvite() error {
	credMu.Lock()
	ws := activeWS
	credMu.Unlock()
	if ws == nil {
		return fmt.Errorf("chưa kết nối máy chủ")
	}
	return ws.writeTextPlain(`{"t":"invite"}`)
}

// requestHistory xin máy chủ lịch sử kết nối (v9), dạng thường như trên;
// kết quả về qua tin history-result ở luồng nhận.
func requestHistory() error {
	credMu.Lock()
	ws := activeWS
	credMu.Unlock()
	if ws == nil {
		return fmt.Errorf("chưa kết nối máy chủ")
	}
	return ws.writeTextPlain(`{"t":"history"}`)
}

// historyEventText dịch mã sự kiện lịch sử sang tiếng Việt; mã lạ thì
// hiện nguyên mã (đổi -/_ thành khoảng trắng) để không mất thông tin.
func historyEventText(ev string) string {
	switch ev {
	case "host-join", "host_join", "host-in", "host":
		return "Máy này (host) vào phòng chờ"
	case "host-leave", "host_leave", "host-out":
		return "Máy này (host) rời phòng"
	case "viewer-join", "viewer_join", "viewer-in", "join":
		return "Người xem vào"
	case "viewer-leave", "viewer_leave", "viewer-out", "leave":
		return "Người xem rời"
	case "invite-create", "invite_created", "invite-created", "invite":
		return "Tạo link mời một lần"
	case "invite-use", "invite_used", "invite-used":
		return "Link mời một lần đã được dùng"
	case "bad-pass", "wrong-pass", "auth-fail", "pass-fail", "badpass":
		return "Nhập sai mật khẩu"
	default:
		return strings.NewReplacer("-", " ", "_", " ").Replace(ev)
	}
}

// sendQueue chứa đường dẫn file chờ gửi sang viewer (kéo thả lên exe
// hoặc gõ lệnh "gui <đường dẫn>" trong console).
var sendQueue = make(chan string, 64)

// audioAvailable: kết quả dò WASAPI loopback lúc khởi động, điền vào info.
var audioAvailable bool

// Mã kết nối hiện tại (cố định hoặc ngẫu nhiên). Lệnh console đổi mã sẽ
// đóng restartCh và cắt phiên WebSocket đang chạy để vòng lặp chính kết
// nối lại ngay bằng mã mới.
var (
	credMu    sync.Mutex
	curCode   string
	curPass   string
	curFixed  bool
	restartCh = make(chan struct{})
	activeWS  *wsConn
)

// snapshotCreds lấy mã hiện tại kèm kênh báo đổi mã của phiên sắp chạy.
func snapshotCreds() (code, pass string, fixed bool, restart <-chan struct{}) {
	credMu.Lock()
	defer credMu.Unlock()
	return curCode, curPass, curFixed, restartCh
}

// setCreds đổi mã kết nối và buộc phiên hiện tại kết nối lại bằng mã mới.
func setCreds(code, pass string, fixed bool) {
	credMu.Lock()
	curCode, curPass, curFixed = code, pass, fixed
	close(restartCh)
	restartCh = make(chan struct{})
	ws := activeWS
	credMu.Unlock()
	if ws != nil {
		ws.conn.Close() // cắt phiên cũ để nối lại ngay bằng mã mới
	}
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

	hidden := false
	consoleOnly := false
	var fileArgs []string
	for _, arg := range os.Args[1:] {
		switch strings.ToLower(arg) {
		case "-nen", "-hidden", "/nen":
			hidden = true
		case "-dung", "-stop", "/dung":
			stopBackground()
			return
		case "-console":
			hidden = false
			consoleOnly = true
		default:
			fileArgs = append(fileArgs, arg)
		}
	}
	if !acquireSingleInstance() {
		// Đã có bản đang chạy nền: báo nó hiện cửa sổ có mã, không im lặng thoát.
		_ = os.WriteFile(showRequestPath(), []byte("show"), 0o644)
		return
	}
	go watchShowRequest()
	writePidFile()
	runningHidden.Store(hidden)
	if hidden {
		openLogFile()
		hideConsole()
	}

	code := randomDigits(6)
	pass := randomDigits(4)
	fixed := false
	if cfg, err := loadFixedConfig(); err != nil {
		fmt.Println("Cấu hình mã cố định lỗi:", err)
		fmt.Println("Tạm dùng mã ngẫu nhiên. Gõ lệnh macodinh để đặt lại mã cố định.")
	} else if cfg != nil {
		askAccept.Store(cfg.ask)
		hostProfile.Store(cfg.profile)
		if cfg.code != "" {
			code, pass, fixed = cfg.code, cfg.pass, true
		}
	}
	credMu.Lock()
	curCode, curPass, curFixed = code, pass, fixed
	credMu.Unlock()
	startTray() // biểu tượng khay hệ thống, cả chế độ nền lẫn console
	name, _ := os.Hostname()
	if name == "" {
		name = "May tinh Windows"
	}

	fmt.Printf("ĐIỀU KHIỂN XA %s — Mã: %s  Mật khẩu: %s (%s)\n", appVersion, code, pass,
		map[bool]string{true: "cố định", false: "ngẫu nhiên"}[fixed])
	fmt.Printf("Link: %s\n", connectLink(code, pass))
	fmt.Printf("Hồ sơ quyền: %s (đổi bằng lệnh quyen xem|hotro|toanquyen). Miễn phí, không giới hạn thời gian phiên.\n",
		profileName(hostProfile.Load()))
	fmt.Println("Đang chờ kết nối. Gõ help xem lệnh, nen chạy nền, Ctrl+C dừng.")
	// Dò âm thanh loopback một lần để báo đúng trong info (im lặng nếu ổn).
	var audioMsg string
	audioAvailable, audioMsg = probeAudio()
	if !audioAvailable {
		fmt.Printf("Âm thanh máy tính: không phát được (%s).\n", audioMsg)
	}

	// File kéo thả lên exe đến qua tham số dòng lệnh: xếp hàng gửi
	// ngay khi có viewer kết nối.
	for _, arg := range fileArgs {
		fmt.Printf("Đã xếp hàng gửi file: %s\n", arg)
		sendQueue <- arg
	}
	if !hidden {
		consoleStarted.Store(true)
		go consoleCommands()
		if !consoleOnly && startGui() {
			hideConsole() // cửa sổ đẹp là mặt chính, console ẩn phía sau
		}
	}
	// Tự kiểm tra bản mới lặng lẽ ở luồng nền, không chặn kết nối.
	go checkUpdateQuiet()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	go func() {
		<-stop
		fmt.Println("\nĐã dừng Điều Khiển Xa.")
		os.Exit(0)
	}()

	// Vòng lặp kết nối lại: giữ nguyên mã + mật khẩu, trừ khi người dùng
	// đổi mã bằng lệnh console thì kết nối lại ngay bằng mã mới.
	backoff := 500 * time.Millisecond
	for {
		code, pass, _, restart := snapshotCreds()
		started := time.Now()
		err := runSession(code, pass, name, restart)
		if time.Since(started) > 30*time.Second {
			backoff = 500 * time.Millisecond // phiên từng sống tốt: nối lại tức thì
		}
		select {
		case <-restart:
			backoff = 500 * time.Millisecond
			continue
		default:
		}
		if err != nil {
			fmt.Printf("Mất kết nối. Đang nối lại sau %s...\n", backoff)
		}
		sleepStart := time.Now()
		select {
		case <-restart:
			backoff = 500 * time.Millisecond
			continue
		case <-time.After(backoff):
		}
		if time.Since(sleepStart) > backoff+5*time.Second {
			backoff = 500 * time.Millisecond // máy vừa thức dậy sau khi ngủ
			continue
		}
		if backoff < 15*time.Second {
			backoff *= 2
			if backoff > 15*time.Second {
				backoff = 15 * time.Second
			}
		}
	}
}

// runSession chạy một phiên WebSocket tới khi rớt hoặc người dùng đổi mã
// (restart đóng); trả lỗi để vòng ngoài nối lại.
func runSession(code, pass, name string, restart <-chan struct{}) error {
	path := fmt.Sprintf("/ws?role=host&code=%s&pass=%s", code, pass)
	ws, err := dialWS(serverHost, path)
	if err != nil {
		return err
	}
	ws.setEncCredentials(code, pass)
	defer ws.conn.Close()
	credMu.Lock()
	activeWS = ws
	credMu.Unlock()
	defer func() {
		credMu.Lock()
		if activeWS == ws {
			activeWS = nil
		}
		credMu.Unlock()
	}()
	fmt.Println("Đã kết nối máy chủ. Đang chờ kết nối...")

	var peerOn atomic.Bool
	// v9 nhiều viewer: acceptPending = đang chờ dongy/tuchoi cho viewer
	// đầu phiên; encAnnounced để chỉ in "mã hóa đã bật" một lần/phiên
	// (người được thăng quyền điều khiển có thể gửi enc-on lại).
	var acceptPending atomic.Bool
	var encAnnounced atomic.Bool
	curViewers.Store(0)
	defer curViewers.Store(0) // phiên rớt thì số người xem không còn đúng
	done := make(chan error, 1)
	sessDone := make(chan struct{})
	defer close(sessDone)

	receiver := newFileReceiver()
	defer receiver.cleanupAll()
	defer stopMicPlayback()
	defer func() {
		setControlBorder(false)
		viewOnly.Store(false)
		setLockInput(false)
		setBlank(false)
	}()
	var doneChans sync.Map // id file đang gửi -> chan bool chờ file-done
	var haveChans sync.Map // id file đang gửi -> chan int64 chờ file-have (nối tiếp)

	// Điều khiển luồng âm thanh loopback theo yêu cầu của viewer.
	var audioMu sync.Mutex
	var audioStop chan struct{}
	stopAudio := func() {
		audioMu.Lock()
		defer audioMu.Unlock()
		if audioStop != nil {
			close(audioStop)
			audioStop = nil
		}
	}
	defer stopAudio()
	startAudio := func() {
		audioMu.Lock()
		defer audioMu.Unlock()
		if audioStop != nil {
			return
		}
		if !audioAvailable {
			fmt.Println("Máy kia yêu cầu âm thanh nhưng máy này không phát được âm thanh.")
			return
		}
		stop := make(chan struct{})
		audioStop = stop
		go func() {
			err := streamAudio(stop, func(pcm []byte) error {
				return ws.writeBinary(pcm) // đã kèm tiền tố 0x03
			})
			audioMu.Lock()
			if audioStop == stop {
				audioStop = nil
			}
			audioMu.Unlock()
			if err != nil {
				fmt.Println("Luồng âm thanh dừng:", err)
			}
		}()
	}

	// Luồng gửi file xếp hàng (kéo thả / lệnh gui) khi có viewer.
	go func() {
		for {
			var path string
			select {
			case <-sessDone:
				return
			case path = <-sendQueue:
			}
			// Chờ viewer vào; phiên rớt thì trả file về hàng đợi.
			for !peerOn.Load() {
				select {
				case <-sessDone:
					select {
					case sendQueue <- path:
					default:
					}
					return
				case <-time.After(200 * time.Millisecond):
				}
			}
			if _, err := os.Stat(path); err != nil {
				fmt.Printf("Không gửi được file %s: %v\n", path, err)
				continue
			}
			logSession("Bắt đầu gửi file: %s", path)
			if err := sendFileToViewer(ws, path, &doneChans, &haveChans); err != nil {
				fmt.Println("Gửi file lỗi:", err)
				select {
				case sendQueue <- path:
				default:
				}
				return // phiên coi như đã rớt, để phiên mới gửi lại
			}
			logSession("Đã gửi file: %s", path)
		}
	}()

	go watchClipboard(ws, &peerOn, sessDone)

	// Luồng nhận lệnh điều khiển.
	go func() {
		for {
			msg, err := ws.readMessage()
			if err != nil {
				done <- err
				return
			}
			if msg.opcode == opBinary {
				// Binary: 0x02 chunk file, 0x04 tiếng micro viewer (v7).
				if peerOn.Load() && canFileClipSys() && len(msg.payload) > 0 && msg.payload[0] == 0x02 {
					receiver.chunk(msg.payload)
				} else if peerOn.Load() && canControl() && len(msg.payload) > 1 && msg.payload[0] == 0x04 {
					feedMic(msg.payload[1:])
				}
				continue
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
				// v9 nhiều viewer (tối đa 8): peer on:true đến mỗi khi
				// viewer vào HOẶC ra mà phòng còn người, kèm viewers/via;
				// on:false chỉ khi viewer cuối cùng rời. Vì vậy trạng
				// thái mã hóa/chấp nhận CHỈ đặt lại ở on:false — viewer
				// thứ hai vào không được làm mất phiên người điều khiển.
				if cm.On {
					n := cm.Viewers
					if n <= 0 {
						n = 1 // máy chủ cũ không kèm viewers
					}
					prev := int(curViewers.Swap(int32(n)))
					if n < prev {
						// Một người rời, phòng còn người: phiên giữ nguyên
						// (máy chủ tự thăng người vào sớm nhất còn lại
						// lên điều khiển nếu người điều khiển vừa rời).
						fmt.Printf("Một người đã rời. Còn %d người đang xem máy này.\n", n)
						logSession("Một viewer rời, còn %d viewer", n)
						continue
					}
					if peerOn.Load() || acceptPending.Load() {
						// Viewer vào thêm giữa phiên (chỉ xem, máy chủ ép
						// quyền): không hỏi chấp nhận lại, không đặt lại
						// mã hóa, chỉ gửi info để họ biết kích thước máy
						// (info phát tới mọi viewer; mã hóa đang bật thì
						// người mới vẫn giải được vì họ có mật khẩu, vào
						// bằng link mời thì máy chủ cấp mật khẩu trong
						// invite-ok để suy khóa). GIỚI HẠN: hỏi chấp nhận
						// chỉ áp dụng cho viewer đầu tiên của phiên —
						// giao thức không cho host chấp nhận/từ chối riêng
						// từng viewer, tin rejected phát tới tất cả nên
						// không dùng để đuổi riêng người vào thêm được.
						fmt.Printf("Có thêm người vào xem máy này (%s). Tổng %d người đang xem; người điều khiển hiện tại giữ nguyên.\n", viaText(cm.Via), n)
						trayBalloon("Điều Khiển Xa", fmt.Sprintf("Có thêm người vào xem máy này (%s). Tổng %d người đang xem.", viaText(cm.Via), n))
						logSession("Viewer vào thêm (%s), tổng %d viewer", cm.Via, n)
						if peerOn.Load() {
							w, h := screenSize()
							info, _ := json.Marshal(map[string]any{
								"t": "info", "w": w, "h": h, "name": name, "kind": "pc",
								"audio": audioAvailable, "enc": true,
								"screens": screenCount(), "screen": int(selectedScreen.Load()), "profile": profileKey(hostProfile.Load()),
							})
							_ = ws.writeText(string(info))
						}
						continue
					}
					// Viewer đầu tiên của phiên mới (phòng vừa trống).
					logSession("Máy điều khiển đã kết nối vào (mã %s, %s, tổng %d viewer)", code, cm.Via, n)
					acceptPeer := func() {
						acceptPending.Store(false)
						peerOn.Store(true)
						setControlBorder(true) // viền xanh báo đang bị điều khiển
						total := curViewers.Load()
						if total <= 0 {
							total = 1
						}
						fmt.Printf("Có người đã kết nối vào máy này (%s). Tổng %d người đang xem.\n", viaText(cm.Via), total)
						trayBalloon("Điều Khiển Xa", fmt.Sprintf("Có người đã kết nối vào máy này (%s). Tổng %d người đang xem.", viaText(cm.Via), total))
						w, h := screenSize()
						info, _ := json.Marshal(map[string]any{
							"t": "info", "w": w, "h": h, "name": name, "kind": "pc",
							"audio": audioAvailable, "enc": true,
							"screens": screenCount(), "screen": int(selectedScreen.Load()), "profile": profileKey(hostProfile.Load()),
						})
						_ = ws.writeText(string(info))
					}
					if askAccept.Load() {
						acceptPending.Store(true)
						_ = ws.writeText(`{"t":"wait-accept"}`)
						fmt.Printf("Có máy muốn điều khiển máy này (%s). Gõ dongy để cho phép, tuchoi để từ chối.\n", viaText(cm.Via))
						trayBalloon("Điều Khiển Xa", fmt.Sprintf("Có máy muốn điều khiển máy này (%s). Mở cửa sổ lệnh gõ dongy để cho phép.", viaText(cm.Via)))
						go func() {
							if waitAccept(sessDone) {
								_ = ws.writeText(`{"t":"accepted"}`)
								logSession("Đã đồng ý cho máy điều khiển vào")
								acceptPeer()
							} else {
								acceptPending.Store(false)
								_ = ws.writeText(`{"t":"rejected"}`)
								logSession("Đã từ chối máy điều khiển")
								fmt.Println("Đã từ chối kết nối điều khiển.")
							}
						}()
					} else {
						acceptPeer()
					}
				} else {
					// Viewer cuối cùng đã rời: lúc này mới đặt lại toàn bộ
					// trạng thái phiên (mã hóa, chấp nhận, chỉ xem...).
					ws.encOn.Store(false)
					encAnnounced.Store(false)
					acceptPending.Store(false)
					curViewers.Store(0)
					peerOn.Store(false)
					setControlBorder(false)
					stopAudio()
					stopMicPlayback()
					viewOnly.Store(false)
					setLockInput(false)
					setBlank(false)
					resolveAccept(false)
					logSession("Máy điều khiển đã ngắt kết nối (phòng trống)")
					fmt.Println("Mọi người đã ngắt kết nối. Đang chờ kết nối...")
				}
			case "enc-on":
				if encAnnounced.CompareAndSwap(false, true) {
					fmt.Println("Mã hóa đầu-cuối: ĐÃ BẬT (AES-256-GCM). Hình, file, tiếng và điều khiển đều được mã hóa.")
					logSession("Mã hóa đầu-cuối đã bật")
				}
			case "ls":
				if peerOn.Load() && canFileClipSys() {
					handleListDir(ws, cm.Path)
				} else if peerOn.Load() {
					blocked, _ := json.Marshal(map[string]any{"t": "chat", "s": profileBlockedMsg()})
					_ = ws.writeText(string(blocked))
				}
			case "getfile":
				if peerOn.Load() && canFileClipSys() {
					handleGetFile(cm.Path)
				} else if peerOn.Load() {
					blocked, _ := json.Marshal(map[string]any{"t": "chat", "s": profileBlockedMsg()})
					_ = ws.writeText(string(blocked))
				}
			case "invite-link":
				// v9: máy chủ cấp link hỗ trợ một lần. In link + hạn
				// dùng, cố sao chép vào clipboard để dán gửi ngay;
				// bong bóng khay hệ thống cho chế độ chạy nền. Không
				// ghi link/token vào nhật ký phiên (là chìa khóa vào máy).
				link := cm.URL
				if link == "" && cm.Token != "" {
					link = fmt.Sprintf("https://%s/#invite=%s", serverHost, cm.Token)
				}
				expText := "30 phút kể từ lúc tạo"
				if cm.Exp > 0 {
					exp := time.UnixMilli(cm.Exp).Local()
					remain := int(time.Until(exp).Minutes())
					if remain < 0 {
						remain = 0
					}
					expText = fmt.Sprintf("đến %s (còn khoảng %d phút)", exp.Format("15:04 ngày 02/01/2006"), remain)
				}
				fmt.Println("Link hỗ trợ một lần (mở bằng trình duyệt, không cần cài đặt, không cần mã/mật khẩu):")
				fmt.Println(" ", link)
				fmt.Printf("Hạn dùng: %s, dùng một lần rồi hết tác dụng.\n", expText)
				if setClipboardText(link) {
					fmt.Println("Đã sao chép link vào clipboard — dán (Ctrl+V) gửi cho người cần hỗ trợ.")
					trayBalloon("Điều Khiển Xa", "Link hỗ trợ một lần đã sao chép, hạn dùng "+expText+". Dán gửi cho người cần hỗ trợ.")
				} else {
					fmt.Println("Không sao chép tự động được — tự bôi đen link ở trên để sao chép.")
					trayBalloon("Điều Khiển Xa", "Đã tạo link hỗ trợ một lần, hạn dùng "+expText+". Mở cửa sổ lệnh để lấy link.")
				}
				logSession("Đã tạo link mời một lần, hạn dùng %s", expText)
			case "history-result":
				// v9: lịch sử kết nối máy chủ giữ (mới nhất trước).
				if len(cm.Items) == 0 {
					fmt.Println("Lịch sử kết nối: chưa có sự kiện nào.")
				} else {
					fmt.Printf("Lịch sử kết nối (%d sự kiện gần nhất, mới nhất trước):\n", len(cm.Items))
					for i, it := range cm.Items {
						when := "không rõ thời gian"
						if it.Ts > 0 {
							ts := it.Ts
							if ts < 100_000_000_000 { // giây thay vì mili giây
								ts *= 1000
							}
							when = time.UnixMilli(ts).Local().Format("15:04:05 ngày 02/01/2006")
						}
						extra := ""
						if it.Via != "" {
							extra += ", " + viaText(it.Via)
						}
						if it.Viewers > 0 {
							extra += fmt.Sprintf(", tổng %d người xem", it.Viewers)
						}
						fmt.Printf("  %d. %s — %s%s\n", i+1, when, historyEventText(it.Ev), extra)
					}
				}
			case "err":
				fmt.Println("Máy chủ báo lỗi:", cm.M)
			case "pong":
				// nhịp giữ kết nối, bỏ qua
			case "ping2":
				pong, _ := json.Marshal(map[string]any{"t": "pong2", "ts": cm.Ts})
				_ = ws.writeText(string(pong))
			case "clip":
				if peerOn.Load() && canFileClipSys() && len(cm.S) <= 100*1024 {
					if setClipboardText(cm.S) {
						fmt.Println("Đã nhận clipboard văn bản từ máy điều khiển.")
					}
				}
			case "quality":
				setQuality(cm.Q)
			case "viewonly":
				viewOnly.Store(cm.On)
				fmt.Printf("Chế độ chỉ xem: %v\n", cm.On)
			case "lockinput":
				if canFileClipSys() {
					setLockInput(cm.On)
				}
			case "blank":
				if canFileClipSys() {
					setBlank(cm.On)
				}
			case "sys":
				if peerOn.Load() && canFileClipSys() {
					doSysCommand(cm.A)
				} else if peerOn.Load() {
					blocked, _ := json.Marshal(map[string]any{"t": "chat", "s": profileBlockedMsg()})
					_ = ws.writeText(string(blocked))
				}
			case "chat":
				fmt.Printf("[Tin nhắn từ máy điều khiển] %s\n", cm.S)
				logSession("Chat từ máy điều khiển: %s", cm.S)
			case "screen":
				if peerOn.Load() {
					idx := setSelectedScreen(cm.I)
					setControlBorder(true) // viền theo màn hình mới
					w, h := screenSize()
					fmt.Printf("Máy điều khiển chọn màn hình %d/%d (%dx%d).\n", idx+1, screenCount(), w, h)
					info, _ := json.Marshal(map[string]any{
						"t": "info", "w": w, "h": h, "name": name, "kind": "pc",
						"audio": audioAvailable, "enc": true,
						"screens": screenCount(), "screen": idx, "profile": profileKey(hostProfile.Load()),
					})
					_ = ws.writeText(string(info))
				}
			case "mic":
				if cm.On && peerOn.Load() && canControl() {
					startMicPlayback()
				} else {
					stopMicPlayback()
				}
			case "tap":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doTap(cm.X, cm.Y)
				}
			case "down":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doDown(cm.X, cm.Y)
				}
			case "move":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doMove(cm.X, cm.Y)
				}
			case "up":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doUp(cm.X, cm.Y)
				}
			case "swipe":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					go doSwipeGuarded(cm.X1, cm.Y1, cm.X2, cm.Y2, cm.Ms)
				}
			case "btn":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doButton(cm.B)
				}
			case "key":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doKey(cm.K)
				}
			case "text":
				if peerOn.Load() && !viewOnly.Load() && canControl() {
					doText(cm.S)
				}
			case "file-begin":
				if !peerOn.Load() || !canFileClipSys() {
					if peerOn.Load() {
						blocked, _ := json.Marshal(map[string]any{"t": "chat", "s": profileBlockedMsg()})
						_ = ws.writeText(string(blocked))
						doneMsg, _ := json.Marshal(map[string]any{"t": "file-done", "id": cm.ID, "ok": false})
						_ = ws.writeText(string(doneMsg))
					}
					continue
				}
				logSession("Bắt đầu nhận file: %s (%d byte)", cm.Name, cm.Size)
				have := receiver.begin(cm.ID, cm.Name, cm.Size, cm.Offset)
				haveMsg, _ := json.Marshal(map[string]any{
					"t": "file-have", "id": cm.ID, "have": have,
				})
				_ = ws.writeText(string(haveMsg))
			case "file-end":
				savedPath, ok := receiver.end(cm.ID)
				logSession("Nhận file xong: %s ok=%v", savedPath, ok)
				doneMsg, _ := json.Marshal(map[string]any{
					"t": "file-done", "id": cm.ID, "ok": ok,
				})
				_ = ws.writeText(string(doneMsg))
				if ok {
					trayBalloon("Điều Khiển Xa", "Đã nhận xong file: "+savedPath)
				}
			case "file-cancel":
				receiver.cancel(cm.ID)
			case "file-done":
				if ch, found := doneChans.Load(cm.ID); found {
					select {
					case ch.(chan bool) <- cm.OK:
					default:
					}
				}
			case "file-have":
				if ch, found := haveChans.Load(cm.ID); found {
					select {
					case ch.(chan int64) <- cm.Have:
					default:
					}
				}
			case "audio":
				if cm.On && peerOn.Load() {
					startAudio()
				} else {
					stopAudio()
					fmt.Println("Máy kia đã tắt âm thanh.")
				}
			}
		}
	}()

	// Luồng ping giữ kết nối mỗi 20 giây.
	go func() {
		t := time.NewTicker(20 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-sessDone:
				return
			case <-t.C:
				if err := ws.writeText(`{"t":"ping"}`); err != nil {
					return
				}
			}
		}
	}()

	// Luồng gửi hình ô lưới (v11): khung đầy đủ 0x01 khi người mới
	// vào/đổi màn hình/đổi chất lượng/mỗi ~5 giây; giữa các khung đầy
	// đủ chỉ gửi ô thay đổi 0x05. Màn hình tĩnh không gửi gì ngoài
	// khung đầy đủ nhịp sống mỗi ~5 giây.
	var lastHash uint64
	var lastSent time.Time
	var lastFull time.Time
	var prevTiles []uint64
	var tileScratch []uint64
	prevFrameW, prevFrameH, prevQMax, prevQJPG := 0, 0, 0, 0
	wasPeer := false
	lastForce := forceFrame.Load()
	staticStreak := 0
	var jpegBuf bytes.Buffer
	adaptReset()
	var lastTick time.Time
	for {
		_, _, gap := effectiveQuality()
		wait := gap
		if !lastTick.IsZero() {
			// Nhịp tính từ đầu vòng trước: chụp+nén+gửi đã tốn một
			// phần gap thì chỉ chờ phần còn lại, fps đúng mục tiêu.
			if elapsed := time.Since(lastTick); elapsed < gap {
				wait = gap - elapsed
			} else {
				wait = time.Millisecond
			}
		}
		if staticStreak > 24 {
			wait = 500 * time.Millisecond // màn hình tĩnh lâu: kiểm thưa, đỡ CPU
		}
		select {
		case <-restart:
			return nil // đổi mã: vòng ngoài nối lại ngay bằng mã mới
		case err := <-done:
			return err
		case <-time.After(wait):
			lastTick = time.Now()
			if !peerOn.Load() {
				staticStreak = 0
				wasPeer = false
				prevTiles = nil
				continue // không ai xem: không chụp màn hình
			}
			img, err := captureScreen()
			if err != nil {
				continue
			}
			now := time.Now()
			forced := forceFrame.Load() != lastForce
			lastForce = forceFrame.Load()
			qMax, qJPG, _ := effectiveQuality()
			// Kích thước khung gửi tính trước không cần thu nhỏ thật:
			// hình tĩnh thì bỏ qua luôn bước thu nhỏ tốn CPU nhất.
			iw, ih := img.Bounds().Dx(), img.Bounds().Dy()
			fw, fh := iw, ih
			if iw > qMax {
				fw = qMax
				fh = ih * qMax / iw
				if fh < 1 {
					fh = 1
				}
			}
			needFull := forced || !wasPeer || prevTiles == nil ||
				fw != prevFrameW || fh != prevFrameH ||
				qMax != prevQMax || qJPG != prevQJPG ||
				now.Sub(lastFull) >= 5*time.Second
			wasPeer = true
			if !needFull && captureWasStatic() {
				staticStreak++
				continue // DXGI báo tĩnh: không băm, không gửi
			}
			h := frameHash(img.Pix)
			if !needFull && h == lastHash {
				staticStreak++
				continue // hình tĩnh: chờ khung đầy đủ nhịp sống 5 giây
			}
			staticStreak = 0
			small := scaleDown(img, qMax)
			cols, rows := tileGrid(fw, fh)
			tiles := tileHashesInto(small, cols, rows, tileScratch)
			sendStart := time.Now()
			sentBytes := 0
			if needFull {
				buf := &jpegBuf
				buf.Reset()
				buf.WriteByte(0x01) // khung đầy đủ JPEG
				if err := jpeg.Encode(buf, small, &jpeg.Options{Quality: qJPG}); err != nil {
					continue
				}
				if err := ws.writeBinary(buf.Bytes()); err != nil {
					return err
				}
				sentBytes = buf.Len()
				lastFull = now
			} else {
				changed := 0
				for i := range tiles {
					if i < len(prevTiles) && tiles[i] != prevTiles[i] {
						changed++
					}
				}
				if changed == 0 {
					continue // lấy mẫu toàn khung đổi nhưng ô nào cũng như cũ
				}
				if changed*5 > len(tiles)*3 {
					// Hơn 60% ô đổi: gửi khung đầy đủ rẻ hơn nhiều ô lẻ.
					buf := &jpegBuf
					buf.Reset()
					buf.WriteByte(0x01)
					if err := jpeg.Encode(buf, small, &jpeg.Options{Quality: qJPG}); err != nil {
						continue
					}
					if err := ws.writeBinary(buf.Bytes()); err != nil {
						return err
					}
					sentBytes = buf.Len()
					lastFull = now
				} else {
					for i := range tiles {
						if i < len(prevTiles) && tiles[i] == prevTiles[i] {
							continue
						}
						payload, err := encodeTile(small, cols, rows, i, qJPG)
						if err != nil {
							continue
						}
						if err := ws.writeBinary(payload); err != nil {
							return err
						}
						sentBytes += len(payload)
					}
				}
			}
			adaptObserve(time.Since(sendStart), sentBytes)
			tileScratch = prevTiles
			prevTiles = tiles
			prevFrameW, prevFrameH, prevQMax, prevQJPG = fw, fh, qMax, qJPG
			lastHash = h
			lastSent = now
			_ = lastSent
		}
	}
}

// frameHash lấy mẫu điểm ảnh rải khắp khung (FNV-1a viết thẳng, không
// cấp phát đối tượng băm mỗi khung).
func frameHash(pix []byte) uint64 {
	h := uint64(14695981039346656037)
	step := len(pix) / 4096
	if step < 4 {
		step = 4
	}
	step = (step / 4) * 4
	for i := 0; i+3 < len(pix); i += step {
		h ^= uint64(pix[i]) | uint64(pix[i+1])<<8 | uint64(pix[i+2])<<16
		h *= 1099511628211
	}
	return h
}

// printHelp liệt kê mọi lệnh console.
func printHelp() {
	code, pass, fixed, _ := snapshotCreds()
	kind := "ngẫu nhiên"
	if fixed {
		kind = "cố định"
	}
	fmt.Println("Các lệnh trong cửa sổ này:")
	fmt.Println("  gui <đường dẫn file/thư mục>      gửi file/thư mục (tự nén zip) sang máy đang điều khiển")
	fmt.Println("  macodinh <mã 6 số> <mật khẩu>     đặt mã cố định (mật khẩu 4-8 số),")
	fmt.Println("                                    áp dụng ngay và mọi lần mở sau")
	fmt.Println("  xoa-macodinh                      xóa mã cố định, quay về mã ngẫu nhiên")
	fmt.Println("  tudong                            bật/tắt tự chạy nền khi đăng nhập Windows")
	fmt.Println("  nen                               ẩn cửa sổ, chạy nền (dừng bằng tham số -dung)")
	fmt.Println("  capnhat                           kiểm tra và cập nhật lên bản mới nhất")
	fmt.Println("  chat <nội dung>                   gửi tin nhắn sang máy đang điều khiển")
	fmt.Println("  hoi                               bật/tắt hỏi chấp nhận trước khi cho điều khiển")
	fmt.Println("  quyen xem|hotro|toanquyen         hồ sơ quyền: Chỉ xem / Hỗ trợ / Toàn quyền")
	fmt.Println("  dongy / tuchoi                    trả lời khi có máy xin điều khiển (chế độ hoi)")
	fmt.Println("  moi                               tạo link hỗ trợ một lần (30 phút, tự sao chép)")
	fmt.Println("  lichsu                            xem lịch sử kết nối gần nhất")
	fmt.Println("  help                              xem danh sách lệnh này")
	fmt.Printf("Phiên bản đang chạy: %s\n", appVersion)
	fmt.Printf("Mã hiện tại (%s): %s  Mật khẩu: %s\n", kind, code, pass)
	fmt.Printf("Link kết nối nhanh: %s\n", connectLink(code, pass))
	fmt.Printf("Hỏi chấp nhận: %v\n", askAccept.Load())
	fmt.Printf("Hồ sơ quyền: %s\n", profileName(hostProfile.Load()))
	if n := curViewers.Load(); n > 0 {
		fmt.Printf("Đang có %d người xem máy này.\n", n)
	}
	if enabled, err := autostartEnabled(); err == nil {
		if enabled {
			fmt.Println("Tự chạy khi đăng nhập Windows: ĐANG BẬT")
		} else {
			fmt.Println("Tự chạy khi đăng nhập Windows: đang tắt")
		}
	}
}

// consoleCommands đọc lệnh gõ trong cửa sổ console. Gõ help để xem mọi lệnh.
func consoleCommands() {
	sc := bufio.NewScanner(os.Stdin)
	sc.Buffer(make([]byte, 0, 64*1024), 1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		lower := strings.ToLower(line)
		fields := strings.Fields(lower) // lệnh + mã/mật khẩu đều không phân biệt hoa thường
		switch {
		case strings.HasPrefix(lower, "gui ") || strings.HasPrefix(lower, "send "):
			// Đường dẫn file có thể chứa dấu cách nên cắt theo tiền tố,
			// không tách theo khoảng trắng.
			path := strings.TrimSpace(line[strings.Index(line, " ")+1:])
			path = strings.Trim(path, "\"")
			if path == "" {
				fmt.Println("Thiếu đường dẫn file. Ví dụ: gui C:\\Users\\Ban\\Downloads\\tai-lieu.pdf")
				continue
			}
			fmt.Printf("Đã xếp hàng gửi file: %s\n", path)
			sendQueue <- path
		case fields[0] == "macodinh":
			if len(fields) != 3 {
				fmt.Println("Cách dùng: macodinh <mã 6 số> <mật khẩu 4-8 số>")
				fmt.Println("Ví dụ:     macodinh 123456 8888")
				continue
			}
			code, pass := fields[1], fields[2]
			if !validFixedCode(code) {
				fmt.Println("Mã cố định phải gồm đúng 6 chữ số.")
				continue
			}
			if !validFixedPass(pass) {
				fmt.Println("Mật khẩu cố định phải gồm 4-8 chữ số.")
				continue
			}
			path, err := saveFixedConfig(code, pass)
			if err != nil {
				fmt.Println("Không lưu được mã cố định:", err)
				continue
			}
			fmt.Printf("Đã đặt mã cố định: mã %s, mật khẩu %s\n", code, pass)
			fmt.Printf("Cấu hình lưu tại: %s\n", path)
			fmt.Println("Đang kết nối lại bằng mã cố định. Máy kia đang kết nối (nếu có) sẽ bị ngắt và cần nhập mã mới.")
			setCreds(code, pass, true)
		case fields[0] == "xoa-macodinh":
			removed, err := deleteFixedConfig()
			if err != nil {
				fmt.Println("Xóa cấu hình mã cố định lỗi:", err)
				continue
			}
			if !removed {
				fmt.Println("Chưa có mã cố định nào để xóa.")
				continue
			}
			code, pass := randomDigits(6), randomDigits(4)
			fmt.Println("Đã xóa mã cố định. Quay về mã ngẫu nhiên:")
			fmt.Printf("  Mã kết nối: %s\n  Mật khẩu:   %s\n", code, pass)
			fmt.Println("Đang kết nối lại bằng mã ngẫu nhiên mới.")
			setCreds(code, pass, false)
		case fields[0] == "tudong":
			// tudong: đảo trạng thái. tudong bat / tudong tat: đặt thẳng.
			var enabled bool
			var err error
			if len(fields) >= 2 && (fields[1] == "bat" || fields[1] == "tat") {
				enabled = fields[1] == "bat"
				err = setAutostart(enabled)
			} else {
				enabled, err = toggleAutostart()
			}
			if err != nil {
				fmt.Println("Đổi tự chạy khi đăng nhập thất bại:", err)
				continue
			}
			if enabled {
				fmt.Println("Tự chạy khi đăng nhập Windows: ĐÃ BẬT. Máy mở lên là chương trình tự chờ kết nối (nên kèm mã cố định).")
			} else {
				fmt.Println("Tự chạy khi đăng nhập Windows: ĐÃ TẮT.")
			}
		case fields[0] == "nen":
			fmt.Println("Đang chuyển sang chạy nền: cửa sổ này sẽ ẩn, chương trình vẫn chờ kết nối.")
			fmt.Println("Muốn dừng bản chạy nền, mở chương trình kèm tham số: -dung")
			openLogFile()
			hideConsole()
			runningHidden.Store(true)
			return
		case strings.HasPrefix(lower, "chat "):
			text := strings.TrimSpace(line[strings.Index(line, " ")+1:])
			credMu.Lock()
			ws := activeWS
			credMu.Unlock()
			if ws == nil {
				fmt.Println("Chưa kết nối máy chủ, chưa gửi được tin nhắn.")
				continue
			}
			msg, _ := json.Marshal(map[string]any{"t": "chat", "s": text})
			if err := ws.writeText(string(msg)); err != nil {
				fmt.Println("Gửi tin nhắn lỗi:", err)
			} else {
				fmt.Println("Đã gửi tin nhắn sang máy điều khiển.")
				logSession("Chat gửi đi: %s", text)
			}
		case fields[0] == "hoi":
			on := !askAccept.Load()
			if err := saveAskConfig(on); err != nil {
				fmt.Println("Lưu cài đặt hỏi chấp nhận lỗi:", err)
				continue
			}
			if on {
				fmt.Println("Hỏi chấp nhận: ĐÃ BẬT. Máy khác vào sẽ phải chờ bạn gõ dongy (chạy nền 30 giây không trả lời thì tự từ chối).")
			} else {
				fmt.Println("Hỏi chấp nhận: ĐÃ TẮT. Ai có mã và mật khẩu là vào điều khiển ngay.")
			}
		case fields[0] == "quyen":
			if len(fields) < 2 {
				fmt.Printf("Hồ sơ quyền hiện tại: %s. Cách dùng: quyen xem | quyen hotro | quyen toanquyen\n", profileName(hostProfile.Load()))
				fmt.Println("  xem       chỉ xem màn hình, không điều khiển/file/clipboard")
				fmt.Println("  hotro     điều khiển + chat, không file/clipboard/lệnh hệ thống")
				fmt.Println("  toanquyen mọi quyền (mặc định)")
				continue
			}
			pr, ok := parseProfile(fields[1])
			if !ok {
				fmt.Println("Hồ sơ không hợp lệ. Cách dùng: quyen xem | quyen hotro | quyen toanquyen")
				continue
			}
			if err := saveProfileConfig(pr); err != nil {
				fmt.Println("Lưu hồ sơ quyền lỗi:", err)
				continue
			}
			fmt.Printf("Hồ sơ quyền: %s (áp dụng ngay cho phiên đang chạy và mọi lần mở sau).\n", profileName(pr))
			logSession("Đổi hồ sơ quyền: %s", profileName(pr))
		case fields[0] == "dongy":
			if !resolveAccept(true) {
				fmt.Println("Không có máy nào đang chờ chấp nhận.")
			}
		case fields[0] == "tuchoi":
			if !resolveAccept(false) {
				fmt.Println("Không có máy nào đang chờ chấp nhận.")
			}
		case fields[0] == "moi" || fields[0] == "invite":
			if err := requestInvite(); err != nil {
				fmt.Println("Chưa tạo được link hỗ trợ:", err)
			} else {
				fmt.Println("Đang xin máy chủ link hỗ trợ một lần...")
			}
		case fields[0] == "lichsu" || fields[0] == "history":
			if err := requestHistory(); err != nil {
				fmt.Println("Chưa xem được lịch sử kết nối:", err)
			} else {
				fmt.Println("Đang xin máy chủ lịch sử kết nối...")
			}
		case fields[0] == "capnhat":
			runUpdate()
		case fields[0] == "help" || fields[0] == "?":
			printHelp()
		default:
			fmt.Println("Lệnh chưa hiểu. Gõ help để xem mọi lệnh.")
		}
	}
}
