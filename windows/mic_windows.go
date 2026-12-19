package main

// Micro hai chiều (giao thức v7): viewer gửi tiếng micro dạng binary
// 0x04 + PCM16LE mono 16kHz, host phát ra loa bằng winmm waveOut
// (chắc chắn hơn WASAPI render tự viết qua syscall, định dạng cố định).

import (
	"fmt"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

var (
	winmm            = syscall.NewLazyDLL("winmm.dll")
	procWaveOutOpen  = winmm.NewProc("waveOutOpen")
	procWaveOutPrep  = winmm.NewProc("waveOutPrepareHeader")
	procWaveOutWrite = winmm.NewProc("waveOutWrite")
	procWaveOutUnprep = winmm.NewProc("waveOutUnprepareHeader")
	procWaveOutReset = winmm.NewProc("waveOutReset")
	procWaveOutClose = winmm.NewProc("waveOutClose")
)

const (
	micWaveFormatPCM   = 1
	waveMapper      = 0xFFFFFFFF // WAVE_MAPPER
	whdrDone        = 0x00000001
	micSampleRate   = 16000
	micMaxQueued    = 25 // ~2,5 giây tiếng; đầy thì bỏ đoạn mới để không trễ dồn
)

// micWaveFormatEx khớp WAVEFORMATEX (18 byte).
type micWaveFormatEx struct {
	wFormatTag      uint16
	nChannels       uint16
	nSamplesPerSec  uint32
	nAvgBytesPerSec uint32
	nBlockAlign     uint16
	wBitsPerSample  uint16
	cbSize          uint16
}

// waveHdr khớp WAVEHDR trên amd64 (48 byte).
type waveHdr struct {
	lpData          uintptr
	dwBufferLength  uint32
	dwBytesRecorded uint32
	dwUser          uintptr
	dwFlags         uint32
	dwLoops         uint32
	lpNext          uintptr
	reserved        uintptr
}

type micBuffer struct {
	hdr  *waveHdr
	data []byte
}

type micPlayer struct {
	mu      sync.Mutex
	hwo     uintptr
	bufs    []*micBuffer
	stopped bool
	done    chan struct{}
}

var (
	micMu     sync.Mutex
	micActive *micPlayer
)

// startMicPlayback mở loa phát tiếng micro từ viewer (nếu chưa mở).
func startMicPlayback() {
	micMu.Lock()
	defer micMu.Unlock()
	if micActive != nil {
		return
	}
	p := &micPlayer{done: make(chan struct{})}
	format := micWaveFormatEx{
		wFormatTag:      micWaveFormatPCM,
		nChannels:       1,
		nSamplesPerSec:  micSampleRate,
		nAvgBytesPerSec: micSampleRate * 2,
		nBlockAlign:     2,
		wBitsPerSample:  16,
	}
	var hwo uintptr
	r, _, _ := procWaveOutOpen.Call(
		uintptr(unsafe.Pointer(&hwo)), waveMapper,
		uintptr(unsafe.Pointer(&format)), 0, 0, 0)
	if r != 0 || hwo == 0 {
		fmt.Printf("Không mở được loa phát tiếng micro (mã lỗi winmm %d).\n", r)
		return
	}
	p.hwo = hwo
	micActive = p
	go p.reaper()
	fmt.Println("Đang phát tiếng micro từ máy điều khiển ra loa.")
}

// stopMicPlayback dừng phát tiếng micro và đóng loa.
func stopMicPlayback() {
	micMu.Lock()
	p := micActive
	micActive = nil
	micMu.Unlock()
	if p == nil {
		return
	}
	p.mu.Lock()
	p.stopped = true
	procWaveOutReset.Call(p.hwo) // đánh dấu mọi buffer là xong
	p.mu.Unlock()
	close(p.done)
	fmt.Println("Đã tắt tiếng micro từ máy điều khiển.")
	// Dọn buffer + đóng thiết bị ở luồng nền, không chặn luồng nhận lệnh.
	go func() {
		time.Sleep(120 * time.Millisecond)
		p.mu.Lock()
		for _, b := range p.bufs {
			procWaveOutUnprep.Call(p.hwo, uintptr(unsafe.Pointer(b.hdr)), unsafe.Sizeof(*b.hdr))
		}
		p.bufs = nil
		procWaveOutClose.Call(p.hwo)
		p.mu.Unlock()
	}()
}

// feedMic nhận một đoạn PCM16LE mono 16kHz từ viewer và xếp hàng phát.
func feedMic(pcm []byte) {
	if len(pcm) < 2 {
		return
	}
	if len(pcm)%2 == 1 {
		pcm = pcm[:len(pcm)-1]
	}
	micMu.Lock()
	p := micActive
	micMu.Unlock()
	if p == nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stopped || len(p.bufs) >= micMaxQueued {
		return // đầy hàng đợi: bỏ đoạn này để tiếng không trễ dồn
	}
	data := make([]byte, len(pcm))
	copy(data, pcm)
	hdr := &waveHdr{
		lpData:         uintptr(unsafe.Pointer(&data[0])),
		dwBufferLength: uint32(len(data)),
	}
	if r, _, _ := procWaveOutPrep.Call(p.hwo, uintptr(unsafe.Pointer(hdr)), unsafe.Sizeof(*hdr)); r != 0 {
		return
	}
	if r, _, _ := procWaveOutWrite.Call(p.hwo, uintptr(unsafe.Pointer(hdr)), unsafe.Sizeof(*hdr)); r != 0 {
		procWaveOutUnprep.Call(p.hwo, uintptr(unsafe.Pointer(hdr)), unsafe.Sizeof(*hdr))
		return
	}
	p.bufs = append(p.bufs, &micBuffer{hdr: hdr, data: data})
}

// reaper dọn các buffer đã phát xong.
func (p *micPlayer) reaper() {
	t := time.NewTicker(30 * time.Millisecond)
	defer t.Stop()
	for {
		select {
		case <-p.done:
			return
		case <-t.C:
		}
		p.mu.Lock()
		kept := p.bufs[:0]
		for _, b := range p.bufs {
			if b.hdr.dwFlags&whdrDone != 0 {
				procWaveOutUnprep.Call(p.hwo, uintptr(unsafe.Pointer(b.hdr)), unsafe.Sizeof(*b.hdr))
			} else {
				kept = append(kept, b)
			}
		}
		// Xóa tham chiếu phần đuôi để GC thu hồi dữ liệu đã phát.
		for i := len(kept); i < len(p.bufs); i++ {
			p.bufs[i] = nil
		}
		p.bufs = kept
		p.mu.Unlock()
	}
}
