package main

// Âm thanh máy tính -> viewer: WASAPI loopback qua COM syscall thuần
// (chỉ thư viện chuẩn). Chuỗi gọi:
//   CoCreateInstance(MMDeviceEnumerator)
//   -> GetDefaultAudioEndpoint(eRender, eConsole)
//   -> IMMDevice::Activate(IAudioClient)
//   -> IAudioClient::GetMixFormat + Initialize(SHARED, LOOPBACK)
//   -> IAudioClient::GetService(IAudioCaptureClient) -> Start
//   -> IAudioCaptureClient::GetBuffer/ReleaseBuffer theo gói
// Mẫu gốc thường float32 48kHz stereo: downmix mono, resample 16kHz,
// đóng gói PCM16LE chunk ~100ms, gửi binary 0x03 + PCM theo giao thức v2.
//
// Mọi lời gọi COM chạy trên một goroutine khóa cứng vào một OS thread
// (runtime.LockOSThread) kèm CoInitializeEx/CoUninitialize trên thread đó,
// vì apartment COM gắn với thread, goroutine Go bình thường có thể nhảy thread.

import (
	"encoding/binary"
	"fmt"
	"runtime"
	"syscall"
	"time"
	"unsafe"
)

var (
	ole32              = syscall.NewLazyDLL("ole32.dll")
	procCoInitializeEx = ole32.NewProc("CoInitializeEx")
	procCoUninitialize = ole32.NewProc("CoUninitialize")
	procCoCreateInst   = ole32.NewProc("CoCreateInstance")
	procCoTaskMemFree  = ole32.NewProc("CoTaskMemFree")
)

const (
	coinitMultithreaded    = 0x0
	clsctxAll              = 0x17 // INPROC_SERVER|INPROC_HANDLER|LOCAL_SERVER|REMOTE_SERVER
	eRender                = 0
	eConsole               = 0
	audclntShareShared     = 0
	audclntFlagLoopback    = 0x00020000
	audclntBufferSilent    = 0x2
	waveFormatPCM          = 1
	waveFormatIEEEFloat    = 3
	waveFormatExtensible   = 0xFFFE
	audioOutRate           = 16000
	audioChunkSamples      = 1600 // 100ms ở 16kHz
)

// guid khớp cấu trúc GUID của Windows (16 byte).
type guid struct {
	Data1 uint32
	Data2 uint16
	Data3 uint16
	Data4 [8]byte
}

var (
	clsidMMDeviceEnumerator = guid{0xBCDE0395, 0xE52F, 0x467C,
		[8]byte{0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E}}
	iidIMMDeviceEnumerator = guid{0xA95664D2, 0x9614, 0x4F35,
		[8]byte{0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6}}
	iidIAudioClient = guid{0x1CB9AD4C, 0xDBFA, 0x4C32,
		[8]byte{0xB1, 0xB2, 0x2E, 0xCF, 0x5F, 0x9C, 0x6A, 0x2E}}
	iidIAudioCaptureClient = guid{0xC8ADBD64, 0xE71E, 0x48A0,
		[8]byte{0xA4, 0xDE, 0x18, 0x5C, 0x39, 0x5C, 0xD3, 0x17}}
	// KSDATAFORMAT_SUBTYPE_IEEE_FLOAT / _PCM: chỉ khác Data1 (3 / 1).
	subtypeIEEEFloat = guid{0x00000003, 0x0000, 0x0010,
		[8]byte{0x80, 0x00, 0x00, 0xAA, 0x00, 0x38, 0x9B, 0x71}}
	subtypePCM = guid{0x00000001, 0x0000, 0x0010,
		[8]byte{0x80, 0x00, 0x00, 0xAA, 0x00, 0x38, 0x9B, 0x71}}
)

// Chỉ số method trong vtable (3 method đầu là IUnknown:
// QueryInterface=0, AddRef=1, Release=2).
const (
	vtRelease                    = 2
	vtEnumGetDefaultEndpoint     = 4  // IMMDeviceEnumerator::GetDefaultAudioEndpoint
	vtDeviceActivate             = 3  // IMMDevice::Activate
	vtClientInitialize           = 3  // IAudioClient::Initialize
	vtClientGetMixFormat         = 8  // IAudioClient::GetMixFormat
	vtClientStart                = 10 // IAudioClient::Start
	vtClientStop                 = 11 // IAudioClient::Stop
	vtClientGetService           = 14 // IAudioClient::GetService
	vtCaptureGetBuffer           = 3  // IAudioCaptureClient::GetBuffer
	vtCaptureReleaseBuffer       = 4  // IAudioCaptureClient::ReleaseBuffer
	vtCaptureGetNextPacketSize   = 5  // IAudioCaptureClient::GetNextPacketSize
)

// comObj là con trỏ interface COM; method đầu tiên của đối tượng là vtable.
type comObj uintptr

func (o comObj) call(index int, args ...uintptr) uintptr {
	vtbl := *(*uintptr)(unsafe.Pointer(o))
	fn := *(*uintptr)(unsafe.Pointer(vtbl + uintptr(index)*unsafe.Sizeof(uintptr(0))))
	all := make([]uintptr, 0, len(args)+1)
	all = append(all, uintptr(o))
	all = append(all, args...)
	r, _, _ := syscall.SyscallN(fn, all...)
	return r
}

func (o comObj) release() {
	if o != 0 {
		o.call(vtRelease)
	}
}

func hrErr(what string, hr uintptr) error {
	return fmt.Errorf("%s lỗi HRESULT 0x%08X", what, uint32(hr))
}

func hrFailed(hr uintptr) bool { return int32(hr) < 0 }

// waveFormatEx khớp WAVEFORMATEX (18 byte dữ liệu).
type waveFormatEx struct {
	FormatTag      uint16
	Channels       uint16
	SamplesPerSec  uint32
	AvgBytesPerSec uint32
	BlockAlign     uint16
	BitsPerSample  uint16
	Size           uint16
}

type sampleKind int

const (
	sampleFloat32 sampleKind = iota
	sampleInt16
	sampleInt32
)

type audioEngine struct {
	enumerator comObj
	device     comObj
	client     comObj
	capture    comObj
	channels   int
	rate       int
	blockAlign int
	kind       sampleKind
	started    bool
	monoBuf    []float32
}

// initAudioEngine dựng toàn bộ chuỗi WASAPI loopback.
// Phải gọi trên thread đã CoInitializeEx.
func initAudioEngine() (*audioEngine, error) {
	e := &audioEngine{}
	fail := func(err error) (*audioEngine, error) {
		e.close()
		return nil, err
	}

	var enumPtr uintptr
	hr, _, _ := procCoCreateInst.Call(
		uintptr(unsafe.Pointer(&clsidMMDeviceEnumerator)),
		0, // pUnkOuter
		clsctxAll,
		uintptr(unsafe.Pointer(&iidIMMDeviceEnumerator)),
		uintptr(unsafe.Pointer(&enumPtr)),
	)
	if hrFailed(hr) {
		return fail(hrErr("CoCreateInstance(MMDeviceEnumerator)", hr))
	}
	e.enumerator = comObj(enumPtr)

	var devPtr uintptr
	hr = e.enumerator.call(vtEnumGetDefaultEndpoint,
		eRender, eConsole, uintptr(unsafe.Pointer(&devPtr)))
	if hrFailed(hr) {
		return fail(hrErr("GetDefaultAudioEndpoint", hr))
	}
	e.device = comObj(devPtr)

	var clientPtr uintptr
	hr = e.device.call(vtDeviceActivate,
		uintptr(unsafe.Pointer(&iidIAudioClient)),
		clsctxAll,
		0, // pActivationParams
		uintptr(unsafe.Pointer(&clientPtr)))
	if hrFailed(hr) {
		return fail(hrErr("IMMDevice::Activate(IAudioClient)", hr))
	}
	e.client = comObj(clientPtr)

	var fmtPtr uintptr
	hr = e.client.call(vtClientGetMixFormat, uintptr(unsafe.Pointer(&fmtPtr)))
	if hrFailed(hr) {
		return fail(hrErr("IAudioClient::GetMixFormat", hr))
	}
	defer procCoTaskMemFree.Call(fmtPtr)
	wfx := (*waveFormatEx)(unsafe.Pointer(fmtPtr))
	e.channels = int(wfx.Channels)
	e.rate = int(wfx.SamplesPerSec)
	e.blockAlign = int(wfx.BlockAlign)
	if e.channels <= 0 || e.rate <= 0 || e.blockAlign <= 0 {
		return fail(fmt.Errorf("định dạng âm thanh lạ: %d kênh, %d Hz, blockAlign %d",
			e.channels, e.rate, e.blockAlign))
	}
	switch wfx.FormatTag {
	case waveFormatIEEEFloat:
		e.kind = sampleFloat32
	case waveFormatPCM:
		switch wfx.BitsPerSample {
		case 16:
			e.kind = sampleInt16
		case 32:
			e.kind = sampleInt32
		default:
			return fail(fmt.Errorf("PCM %d bit chưa hỗ trợ", wfx.BitsPerSample))
		}
	case waveFormatExtensible:
		// WAVEFORMATEXTENSIBLE: SubFormat GUID nằm ở offset 24 byte.
		sub := *(*guid)(unsafe.Pointer(fmtPtr + 24))
		switch {
		case sub == subtypeIEEEFloat:
			e.kind = sampleFloat32
		case sub == subtypePCM && wfx.BitsPerSample == 16:
			e.kind = sampleInt16
		case sub == subtypePCM && wfx.BitsPerSample == 32:
			e.kind = sampleInt32
		default:
			return fail(fmt.Errorf("định dạng mở rộng chưa hỗ trợ (bits=%d)", wfx.BitsPerSample))
		}
	default:
		return fail(fmt.Errorf("wFormatTag 0x%04X chưa hỗ trợ", wfx.FormatTag))
	}

	// Initialize: shared + loopback, đệm 1 giây (10000000 đơn vị 100ns),
	// periodicity 0 (bắt buộc ở shared mode), không session GUID riêng.
	hr = e.client.call(vtClientInitialize,
		audclntShareShared,
		audclntFlagLoopback,
		10000000,
		0,
		fmtPtr,
		0)
	if hrFailed(hr) {
		return fail(hrErr("IAudioClient::Initialize(loopback)", hr))
	}

	var capPtr uintptr
	hr = e.client.call(vtClientGetService,
		uintptr(unsafe.Pointer(&iidIAudioCaptureClient)),
		uintptr(unsafe.Pointer(&capPtr)))
	if hrFailed(hr) {
		return fail(hrErr("IAudioClient::GetService(IAudioCaptureClient)", hr))
	}
	e.capture = comObj(capPtr)
	return e, nil
}

func (e *audioEngine) close() {
	if e.started && e.client != 0 {
		e.client.call(vtClientStop)
		e.started = false
	}
	e.capture.release()
	e.client.release()
	e.device.release()
	e.enumerator.release()
	e.capture, e.client, e.device, e.enumerator = 0, 0, 0, 0
}

// readPacket lấy một gói mẫu nếu có; trả về mẫu mono float32.
// hadPacket=false nghĩa là chưa có gói mới.
func (e *audioEngine) readPacket() (mono []float32, hadPacket bool, err error) {
	var packetFrames uint32
	hr := e.capture.call(vtCaptureGetNextPacketSize,
		uintptr(unsafe.Pointer(&packetFrames)))
	if hrFailed(hr) {
		return nil, false, hrErr("GetNextPacketSize", hr)
	}
	if packetFrames == 0 {
		return nil, false, nil
	}
	var dataPtr uintptr
	var framesRead uint32
	var flags uint32
	var devicePos uint64
	var qpcPos uint64
	hr = e.capture.call(vtCaptureGetBuffer,
		uintptr(unsafe.Pointer(&dataPtr)),
		uintptr(unsafe.Pointer(&framesRead)),
		uintptr(unsafe.Pointer(&flags)),
		uintptr(unsafe.Pointer(&devicePos)),
		uintptr(unsafe.Pointer(&qpcPos)))
	if hrFailed(hr) {
		return nil, false, hrErr("GetBuffer", hr)
	}
	if cap(e.monoBuf) < int(framesRead) {
		e.monoBuf = make([]float32, framesRead)
	}
	mono = e.monoBuf[:framesRead]
	for i := range mono {
		mono[i] = 0
	}
	if flags&audclntBufferSilent == 0 && dataPtr != 0 {
		bytesPerSample := e.blockAlign / e.channels
		for i := 0; i < int(framesRead); i++ {
			var sum float32
			for ch := 0; ch < e.channels; ch++ {
				off := uintptr(i*e.blockAlign + ch*bytesPerSample)
				p := unsafe.Pointer(dataPtr + off)
				switch e.kind {
				case sampleFloat32:
					sum += *(*float32)(p)
				case sampleInt16:
					sum += float32(*(*int16)(p)) / 32768
				case sampleInt32:
					sum += float32(float64(*(*int32)(p)) / 2147483648)
				}
			}
			mono[i] = sum / float32(e.channels)
		}
	}
	// flags SILENT: giữ nguyên mảng 0 (im lặng) để nhịp thời gian không đứt.
	hr = e.capture.call(vtCaptureReleaseBuffer, uintptr(framesRead))
	if hrFailed(hr) {
		return nil, false, hrErr("ReleaseBuffer", hr)
	}
	return mono, true, nil
}

// resampler hạ mẫu mono về 16kHz bằng nội suy tuyến tính,
// giữ phần dư giữa các gói để không đứt nhịp.
type resampler struct {
	buf  []float32
	pos  float64 // vị trí đọc phân số trong buf
	step float64 // mẫu vào cho mỗi mẫu ra
}

func newResampler(inRate int) *resampler {
	return &resampler{step: float64(inRate) / audioOutRate}
}

// push thêm mẫu vào, trả các chunk PCM16LE đủ 100ms (1600 mẫu) đã sẵn sàng.
func (r *resampler) push(mono []float32) [][]byte {
	r.buf = append(r.buf, mono...)
	var chunks [][]byte
	for {
		need := r.pos + float64(audioChunkSamples-1)*r.step
		if need+1 >= float64(len(r.buf)) {
			break
		}
		pcm := make([]byte, 1+audioChunkSamples*2)
		pcm[0] = 0x03 // tiền tố binary tiếng host, main gửi thẳng
		for i := 0; i < audioChunkSamples; i++ {
			p := r.pos + float64(i)*r.step
			idx := int(p)
			frac := float32(p - float64(idx))
			v := r.buf[idx]*(1-frac) + r.buf[idx+1]*frac
			if v > 1 {
				v = 1
			} else if v < -1 {
				v = -1
			}
			binary.LittleEndian.PutUint16(pcm[1+i*2:], uint16(int16(v*32767)))
		}
		chunks = append(chunks, pcm)
		r.pos += float64(audioChunkSamples) * r.step
	}
	// Bỏ phần mẫu đã dùng, giữ lại từ vị trí nguyên gần nhất.
	drop := int(r.pos)
	if drop > 0 {
		r.buf = append(r.buf[:0], r.buf[drop:]...)
		r.pos -= float64(drop)
	}
	return chunks
}

// probeAudio thử dựng chuỗi WASAPI một lần để biết máy có phát được
// âm thanh không (điền vào info "audio"), rồi tháo ra ngay.
func probeAudio() (bool, string) {
	type result struct {
		ok  bool
		msg string
	}
	ch := make(chan result, 1)
	go func() {
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()
		hr, _, _ := procCoInitializeEx.Call(0, coinitMultithreaded)
		if hrFailed(hr) {
			ch <- result{false, fmt.Sprintf("CoInitializeEx lỗi HRESULT 0x%08X", uint32(hr))}
			return
		}
		defer procCoUninitialize.Call()
		e, err := initAudioEngine()
		if err != nil {
			ch <- result{false, err.Error()}
			return
		}
		msg := fmt.Sprintf("%d Hz, %d kênh", e.rate, e.channels)
		e.close()
		ch <- result{true, msg}
	}()
	r := <-ch
	return r.ok, r.msg
}

// streamAudio chạy vòng lặp thu âm thanh loopback và gửi từng chunk PCM
// qua send cho tới khi stop đóng hoặc gặp lỗi. Chặn (blocking) —
// phía gọi chạy nó trong goroutine riêng.
func streamAudio(stop <-chan struct{}, send func(pcm []byte) error) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	hr, _, _ := procCoInitializeEx.Call(0, coinitMultithreaded)
	if hrFailed(hr) {
		return fmt.Errorf("CoInitializeEx lỗi HRESULT 0x%08X", uint32(hr))
	}
	defer procCoUninitialize.Call()

	e, err := initAudioEngine()
	if err != nil {
		return err
	}
	defer e.close()

	hr = e.client.call(vtClientStart)
	if hrFailed(hr) {
		return hrErr("IAudioClient::Start", hr)
	}
	e.started = true
	fmt.Printf("Đang phát âm thanh máy tính sang máy kia (%d Hz, %d kênh -> mono 16kHz).\n",
		e.rate, e.channels)

	rs := newResampler(e.rate)
	for {
		select {
		case <-stop:
			return nil
		default:
		}
		mono, had, err := e.readPacket()
		if err != nil {
			return err
		}
		if !had {
			select {
			case <-stop:
				return nil
			case <-time.After(10 * time.Millisecond):
			}
			continue
		}
		for _, pcm := range rs.push(mono) {
			select {
			case <-stop:
				return nil
			default:
			}
			if err := send(pcm); err != nil {
				return err
			}
		}
	}
}
