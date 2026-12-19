package main

// Chạy nền trên Windows: ẩn cửa sổ console, một bản duy nhất, nhật ký file,
// dừng bản chạy nền bằng tham số -dung.

import (
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

var (
	kernel32BG      = syscall.NewLazyDLL("kernel32.dll")
	user32BG        = syscall.NewLazyDLL("user32.dll")
	procGetConsoleW = kernel32BG.NewProc("GetConsoleWindow")
	procShowWindow  = user32BG.NewProc("ShowWindow")
	procCreateMutex = kernel32BG.NewProc("CreateMutexW")
	procOpenProcess = kernel32BG.NewProc("OpenProcess")
	procTerminate   = kernel32BG.NewProc("TerminateProcess")
	procCloseHandle = kernel32BG.NewProc("CloseHandle")
)

const swHide = 0

func hideConsole() {
	hwnd, _, _ := procGetConsoleW.Call()
	if hwnd != 0 {
		procShowWindow.Call(hwnd, swHide)
	}
}

// acquireSingleInstance trả false nếu đã có một bản Điều Khiển Xa đang chạy.
func acquireSingleInstance() bool {
	name, _ := syscall.UTF16PtrFromString("DieuKhienXaSingleInstance")
	_, _, errno := procCreateMutex.Call(0, 0, uintptr(unsafe.Pointer(name)))
	return errno != syscall.Errno(183) // ERROR_ALREADY_EXISTS
}

func pidPath() string { return filepath.Join(exeDir(), "dieu-khien-xa.pid") }

func writePidFile() {
	_ = os.WriteFile(pidPath(), []byte(strconv.Itoa(os.Getpid())), 0o644)
}

// stopBackground dừng bản đang chạy nền (đọc pid từ file cạnh exe).
func stopBackground() {
	data, err := os.ReadFile(pidPath())
	if err != nil {
		fmt.Println("Không thấy bản chạy nền nào (thiếu file dieu-khien-xa.pid cạnh chương trình).")
		return
	}
	pid, err := strconv.Atoi(strings.TrimSpace(string(data)))
	if err != nil || pid <= 0 {
		fmt.Println("File pid không hợp lệ.")
		return
	}
	const processTerminate = 0x0001
	h, _, _ := procOpenProcess.Call(processTerminate, 0, uintptr(pid))
	if h == 0 {
		fmt.Println("Không mở được tiến trình chạy nền, có thể nó đã dừng.")
		return
	}
	procTerminate.Call(h, 0)
	procCloseHandle.Call(h)
	_ = os.Remove(pidPath())
	fmt.Println("Đã dừng bản Điều Khiển Xa chạy nền.")
}

// openLogFile chuyển mọi dòng in ra console vào file nhật ký khi chạy ẩn.
func openLogFile() {
	path := filepath.Join(exeDir(), "dieu-khien-xa.log")
	if info, err := os.Stat(path); err == nil && info.Size() > 1024*1024 {
		_ = os.Rename(path, path+".cu")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err == nil {
		os.Stdout = f
		os.Stderr = f
	}
}

func showRequestPath() string { return filepath.Join(os.TempDir(), "dieukhienxa-show.txt") }

// watchShowRequest: mở chương trình lần nữa khi đang chạy nền thì hiện
// cửa sổ đẹp có mã/mật khẩu thay vì không thấy gì.
func watchShowRequest() {
	for {
		time.Sleep(500 * time.Millisecond)
		if _, err := os.Stat(showRequestPath()); err == nil {
			_ = os.Remove(showRequestPath())
			runningHidden.Store(false)
			if guiHwnd.Load() != 0 {
				showGuiWindow()
			} else if !startGui() {
				showConsoleWindow()
			}
		}
	}
}
