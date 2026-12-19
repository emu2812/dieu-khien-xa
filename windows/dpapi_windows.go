package main

// Mã hóa mật khẩu cố định bằng DPAPI của Windows: file cấu hình chỉ
// chứa dữ liệu đã mã hóa gắn với tài khoản Windows hiện tại, đọc file
// không thấy mật khẩu. Bản cũ lưu chữ thường vẫn đọc được và tự
// chuyển sang dạng mã hóa ở lần lưu tiếp theo.

import (
	"encoding/base64"
	"strings"
	"syscall"
	"unsafe"
)

var (
	crypt32              = syscall.NewLazyDLL("crypt32.dll")
	procCryptProtectData = crypt32.NewProc("CryptProtectData")
	procCryptUnprotect   = crypt32.NewProc("CryptUnprotectData")
	kernel32             = syscall.NewLazyDLL("kernel32.dll")
	procLocalFree        = kernel32.NewProc("LocalFree")
)

type dataBlob struct {
	cb uint32
	pb *byte
}

func dpapiCall(proc *syscall.LazyProc, in []byte) ([]byte, bool) {
	if len(in) == 0 {
		return nil, false
	}
	inBlob := dataBlob{cb: uint32(len(in)), pb: &in[0]}
	var outBlob dataBlob
	r, _, _ := proc.Call(
		uintptr(unsafe.Pointer(&inBlob)), 0, 0, 0, 0, 0,
		uintptr(unsafe.Pointer(&outBlob)))
	if r == 0 || outBlob.pb == nil || outBlob.cb == 0 {
		return nil, false
	}
	out := make([]byte, outBlob.cb)
	copy(out, unsafe.Slice(outBlob.pb, int(outBlob.cb)))
	procLocalFree.Call(uintptr(unsafe.Pointer(outBlob.pb)))
	return out, true
}

// protectPass trả chuỗi lưu vào file cấu hình; DPAPI lỗi thì trả mật
// khẩu gốc để không mất khả năng lưu (trường hợp cực hiếm).
func protectPass(pass string) string {
	enc, ok := dpapiCall(procCryptProtectData, []byte(pass))
	if !ok {
		return pass
	}
	return "dpapi:" + base64.StdEncoding.EncodeToString(enc)
}

// unprotectPass đọc mật khẩu từ file cấu hình, chấp nhận cả dạng cũ.
func unprotectPass(stored string) string {
	if !strings.HasPrefix(stored, "dpapi:") {
		return stored
	}
	raw, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(stored, "dpapi:"))
	if err != nil {
		return ""
	}
	dec, ok := dpapiCall(procCryptUnprotect, raw)
	if !ok {
		return ""
	}
	return string(dec)
}
