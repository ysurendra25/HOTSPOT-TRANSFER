//go:build !windows

package main

// Non-Windows: the clipboard hub still serves the phone and browsers, it
// just is not synced to a desktop clipboard (there is none here).

func startClipboardSync() {}

func setNativeClipboardText(text string) {}
