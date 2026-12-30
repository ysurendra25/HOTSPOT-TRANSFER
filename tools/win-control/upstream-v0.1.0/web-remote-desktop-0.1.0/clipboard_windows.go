//go:build windows

package main

import (
	"syscall"
	"time"
	"unicode/utf16"
	"unsafe"
)

// Real Windows clipboard sync through user32/kernel32, called through
// syscall like the input injection, so the binary stays CGo-free.
// CF_UNICODETEXT is the format every modern app writes; copying in any
// Windows app is picked up by the poll below, and text sent by the phone
// is written back so it pastes anywhere on the PC.

var (
	clipUser32                 = syscall.NewLazyDLL("user32.dll")
	clipKernel32               = syscall.NewLazyDLL("kernel32.dll")
	procOpenClipboard          = clipUser32.NewProc("OpenClipboard")
	procCloseClipboard         = clipUser32.NewProc("CloseClipboard")
	procEmptyClipboard         = clipUser32.NewProc("EmptyClipboard")
	procSetClipboardData       = clipUser32.NewProc("SetClipboardData")
	procGetClipboardData       = clipUser32.NewProc("GetClipboardData")
	procIsClipboardFormatAvail = clipUser32.NewProc("IsClipboardFormatAvailable")
	procGlobalAlloc            = clipKernel32.NewProc("GlobalAlloc")
	procGlobalLock             = clipKernel32.NewProc("GlobalLock")
	procGlobalUnlock           = clipKernel32.NewProc("GlobalUnlock")
	procGlobalFree             = clipKernel32.NewProc("GlobalFree")
)

const (
	cfUnicodeText  = 13
	gmemMoveable   = 0x0002
	clipboardPoll  = 700 * time.Millisecond
)

func startClipboardSync() {
	go func() {
		for {
			time.Sleep(clipboardPoll)
			if text, ok := readNativeClipboardText(); ok {
				// setClipboardHub ignores empties and unchanged text.
				setClipboardHub(text, "laptop")
			}
		}
	}()
}

func setNativeClipboardText(text string) {
	_ = writeNativeClipboardText(text)
}

//go:nocheckptr
// The HGLOBAL pointer comes from GlobalLock as a uintptr; vet's unsafeptr
// cannot see that, so these conversions carry the directive x/sys uses.
func readNativeClipboardText() (string, bool) {
	available, _, _ := procIsClipboardFormatAvail.Call(uintptr(cfUnicodeText))
	if available == 0 {
		return "", false
	}
	opened, _, _ := procOpenClipboard.Call(0)
	if opened == 0 {
		return "", false
	}
	defer func() { _, _, _ = procCloseClipboard.Call() }()
	handle, _, _ := procGetClipboardData.Call(uintptr(cfUnicodeText))
	if handle == 0 {
		return "", false
	}
	ptr, _, _ := procGlobalLock.Call(handle)
	if ptr == 0 {
		return "", false
	}
	defer func() { _, _, _ = procGlobalUnlock.Call(handle) }()
	// Walk the UTF-16 string until its NUL terminator.
	base := unsafe.Pointer(ptr)
	var units []uint16
	for i := 0; ; i++ {
		unit := *(*uint16)(unsafe.Add(base, uintptr(i*2)))
		if unit == 0 {
			break
		}
		units = append(units, unit)
		if len(units) > maxClipboardChars*2 {
			break
		}
	}
	return string(utf16.Decode(units)), true
}

//go:nocheckptr
// The HGLOBAL pointer comes from GlobalLock as a uintptr; vet's unsafeptr
// cannot see that, so these conversions carry the directive x/sys uses.
func writeNativeClipboardText(text string) bool {
	opened, _, _ := procOpenClipboard.Call(0)
	if opened == 0 {
		return false
	}
	defer func() { _, _, _ = procCloseClipboard.Call() }()
	if emptied, _, _ := procEmptyClipboard.Call(); emptied == 0 {
		return false
	}
	units := utf16.Encode([]rune(text))
	size := uintptr((len(units) + 1) * 2)
	handle, _, _ := procGlobalAlloc.Call(uintptr(gmemMoveable), size)
	if handle == 0 {
		return false
	}
	ptr, _, _ := procGlobalLock.Call(handle)
	if ptr == 0 {
		_, _, _ = procGlobalFree.Call(handle)
		return false
	}
	dest := unsafe.Slice((*uint16)(unsafe.Pointer(ptr)), len(units)+1)
	copy(dest, units)
	dest[len(units)] = 0
	_, _, _ = procGlobalUnlock.Call(handle)
	// After a successful SetClipboardData the system owns the handle.
	set, _, _ := procSetClipboardData.Call(uintptr(cfUnicodeText), handle)
	if set == 0 {
		_, _, _ = procGlobalFree.Call(handle)
		return false
	}
	return true
}
