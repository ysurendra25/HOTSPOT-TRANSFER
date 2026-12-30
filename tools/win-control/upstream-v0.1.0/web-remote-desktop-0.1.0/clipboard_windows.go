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
	clipNtdll                  = syscall.NewLazyDLL("ntdll.dll")
	procOpenClipboard          = clipUser32.NewProc("OpenClipboard")
	procCloseClipboard         = clipUser32.NewProc("CloseClipboard")
	procEmptyClipboard         = clipUser32.NewProc("EmptyClipboard")
	procSetClipboardData       = clipUser32.NewProc("SetClipboardData")
	procGetClipboardData       = clipUser32.NewProc("GetClipboardData")
	procIsClipboardFormatAvail = clipUser32.NewProc("IsClipboardFormatAvailable")
	procGlobalAlloc  = clipKernel32.NewProc("GlobalAlloc")
	procGlobalFree   = clipKernel32.NewProc("GlobalFree")
	procGlobalLock   = clipKernel32.NewProc("GlobalLock")
	procGlobalUnlock = clipKernel32.NewProc("GlobalUnlock")
	procGlobalSize   = clipKernel32.NewProc("GlobalSize")
	procRtlMoveMemory = clipNtdll.NewProc("RtlMoveMemory")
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
	// Copy the locked block into a Go buffer with RtlMoveMemory. The locked
	// address travels as a plain uintptr argument, so no uintptr-to-pointer
	// conversion (which vet's unsafeptr pass rejects) is needed anywhere.
	size, _, _ := procGlobalSize.Call(handle)
	maxBytes := uintptr((maxClipboardChars*2 + 1) * 2)
	if size == 0 {
		return "", false
	}
	if size > maxBytes {
		size = maxBytes
	}
	size &^= 1
	words := make([]uint16, int(size/2))
	if len(words) == 0 {
		return "", true
	}
	_, _, _ = procRtlMoveMemory.Call(uintptr(unsafe.Pointer(&words[0])), ptr, size)
	n := 0
	for n < len(words) && words[n] != 0 {
		n++
	}
	return string(utf16.Decode(words[:n])), true
}

func writeNativeClipboardText(text string) bool {
	opened, _, _ := procOpenClipboard.Call(0)
	if opened == 0 {
		return false
	}
	defer func() { _, _, _ = procCloseClipboard.Call() }()
	if emptied, _, _ := procEmptyClipboard.Call(); emptied == 0 {
		return false
	}
	units := append(utf16.Encode([]rune(text)), 0)
	size := uintptr(len(units) * 2)
	handle, _, _ := procGlobalAlloc.Call(uintptr(gmemMoveable), size)
	if handle == 0 {
		return false
	}
	ptr, _, _ := procGlobalLock.Call(handle)
	if ptr == 0 {
		_, _, _ = procGlobalFree.Call(handle)
		return false
	}
	// Copy from the Go slice into the locked block (see the read side for why
	// the locked address stays a plain uintptr argument).
	_, _, _ = procRtlMoveMemory.Call(ptr, uintptr(unsafe.Pointer(&units[0])), size)
	_, _, _ = procGlobalUnlock.Call(handle)
	// After a successful SetClipboardData the system owns the handle.
	set, _, _ := procSetClipboardData.Call(uintptr(cfUnicodeText), handle)
	if set == 0 {
		_, _, _ = procGlobalFree.Call(handle)
		return false
	}
	return true
}
