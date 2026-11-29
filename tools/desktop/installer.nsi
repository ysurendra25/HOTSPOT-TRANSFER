; PocketBridge Desktop installer: per user (no administrator), Start menu
; entry with the app's AppUserModelID, optional desktop shortcut, optional
; start with Windows, uninstaller, and in-place upgrades (the running copy is
; asked to quit first, so its files can be replaced).
;
; Built by tools/desktop/build-desktop.sh:
; makensis -DARCH=x64|arm64 -DVERSION=0.7.0.1 -DSTAGE=<folder with the files> -DOUTFILE=<setup.exe> installer.nsi
; STAGE holds PocketBridge-Desktop.exe, WebView2Loader.dll, README.txt,
; LICENSE.txt and THIRD_PARTY_NOTICES.md.
;
; Written for PocketBridge (Apache-2.0). Ideas only, no code, from TwinDesk's
; Windows installer (GPL-3.0): close a running copy instead of asking, then
; replace every file; one installer per architecture.

Unicode true
ManifestDPIAware true
SetCompressor /SOLID lzma

!ifndef ARCH
  !error "Define ARCH (x64 or arm64)"
!endif
!ifndef VERSION
  !error "Define VERSION (for example 0.7.0.1)"
!endif
!ifndef STAGE
  !error "Define STAGE (the folder holding the files to install)"
!endif
!ifndef OUTFILE
  !define OUTFILE "PocketBridge-Desktop-${VERSION}-win-${ARCH}-setup.exe"
!endif

!define APPNAME   "PocketBridge Desktop"
!define EXE       "PocketBridge-Desktop.exe"
!define AUMID     "PocketBridge.Desktop"
!define UNINSTKEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\PocketBridgeDesktop"
!define RUNKEY    "Software\Microsoft\Windows\CurrentVersion\Run"
!define RUNVALUE  "PocketBridge Desktop"

!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"
!include "FileFunc.nsh"
!include "Sections.nsh"

Name "${APPNAME}"
OutFile "${OUTFILE}"
RequestExecutionLevel user
InstallDir "$LOCALAPPDATA\Programs\PocketBridge Desktop"
InstallDirRegKey HKCU "${UNINSTKEY}" "InstallLocation"
BrandingText "${APPNAME} ${VERSION} (${ARCH})"

VIProductVersion "${VERSION}"
VIAddVersionKey "ProductName" "${APPNAME}"
VIAddVersionKey "FileDescription" "${APPNAME} ${VERSION} setup (${ARCH})"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "PocketBridge contributors (Apache-2.0)"

!define MUI_ICON "${__FILEDIR__}/icon.ico"
!define MUI_UNICON "${__FILEDIR__}/icon.ico"
!define MUI_ABORTWARNING
!define MUI_COMPONENTSPAGE_SMALLDESC
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Start ${APPNAME}"
!define MUI_FINISHPAGE_RUN_FUNCTION LaunchApp

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Var WasRunning

; Ask a running copy to quit (it frees 127.0.0.1:7071 and its exe); --quit
; exits 0 when it stopped one. Then make sure nothing holds the exe.
!macro StopRunningApp
  StrCpy $WasRunning "0"
  IfFileExists "$INSTDIR\${EXE}" 0 noquit
    nsExec::Exec '"$INSTDIR\${EXE}" --quit'
    Pop $0
    StrCmp $0 "0" 0 +2
      StrCpy $WasRunning "1"
  noquit:
  nsExec::Exec 'taskkill /F /IM "${EXE}"'
  Pop $0
  Sleep 300
!macroend


Function LaunchApp
  Exec '"$INSTDIR\${EXE}"'
FunctionEnd

Section "${APPNAME}" SecApp
  SectionIn RO
  SetShellVarContext current
  !insertmacro StopRunningApp
  SetOutPath "$INSTDIR"
  SetOverwrite on
  File "${STAGE}/${EXE}"
  File "${STAGE}/WebView2Loader.dll"
  File "${STAGE}/README.txt"
  File "${STAGE}/LICENSE.txt"
  File "${STAGE}/THIRD_PARTY_NOTICES.md"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  ; Start menu entry carrying the AppUserModelID the app sets on itself, so its
  ; windows, taskbar button and the entry are one app.
  Delete "$SMPROGRAMS\${APPNAME}.lnk"
  CreateShortcut "$SMPROGRAMS\${APPNAME}.lnk" "$INSTDIR\${EXE}" "" "$INSTDIR\${EXE}" 0 SW_SHOWNORMAL "" "${APPNAME}"
  nsExec::Exec '"$INSTDIR\${EXE}" --stamp-shortcut "$SMPROGRAMS\${APPNAME}.lnk"'
  Pop $0

  WriteRegStr HKCU "${UNINSTKEY}" "DisplayName" "${APPNAME}"
  WriteRegStr HKCU "${UNINSTKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTKEY}" "Publisher" "PocketBridge"
  WriteRegStr HKCU "${UNINSTKEY}" "DisplayIcon" '"$INSTDIR\${EXE}",0'
  WriteRegStr HKCU "${UNINSTKEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINSTKEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "${UNINSTKEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegStr HKCU "${UNINSTKEY}" "URLInfoAbout" "https://github.com/ysurendra25/HOTSPOT-TRANSFER"
  WriteRegStr HKCU "${UNINSTKEY}" "Architecture" "${ARCH}"
  WriteRegDWORD HKCU "${UNINSTKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTKEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKCU "${UNINSTKEY}" "EstimatedSize" "$0"
SectionEnd

Section /o "Desktop shortcut" SecDesktop
  SetShellVarContext current
  Delete "$DESKTOP\${APPNAME}.lnk"
  CreateShortcut "$DESKTOP\${APPNAME}.lnk" "$INSTDIR\${EXE}" "" "$INSTDIR\${EXE}" 0 SW_SHOWNORMAL "" "${APPNAME}"
  nsExec::Exec '"$INSTDIR\${EXE}" --stamp-shortcut "$DESKTOP\${APPNAME}.lnk"'
  Pop $0
SectionEnd

Section "Start with Windows (in the tray)" SecAutostart
  WriteRegStr HKCU "${RUNKEY}" "${RUNVALUE}" '"$INSTDIR\${EXE}" --hidden'
SectionEnd

Section "-finish"
  ; Unticked autostart on an upgrade removes the old value.
  ${IfNot} ${SectionIsSelected} ${SecAutostart}
    DeleteRegValue HKCU "${RUNKEY}" "${RUNVALUE}"
  ${EndIf}
  ; A silent upgrade (/S) brings back a copy that was running, in the tray.
  ${If} ${Silent}
  ${AndIf} $WasRunning == "1"
    Exec '"$INSTDIR\${EXE}" --hidden'
  ${EndIf}
SectionEnd

Function .onInit
  SetShellVarContext current
  !if "${ARCH}" == "arm64"
    ${IfNot} ${IsNativeARM64}
      MessageBox MB_ICONSTOP|MB_OK "This is the ARM64 build of ${APPNAME}. This PC is not an ARM64 PC: download PocketBridge-Desktop-${VERSION}-win-x64-setup.exe instead." /SD IDOK
      SetErrorLevel 3
      Abort
    ${EndIf}
  !else
    ${IfNot} ${RunningX64}
      MessageBox MB_ICONSTOP|MB_OK "${APPNAME} needs 64-bit Windows 10 or 11." /SD IDOK
      SetErrorLevel 3
      Abort
    ${EndIf}
    ${If} ${IsNativeARM64}
      MessageBox MB_ICONINFORMATION|MB_OKCANCEL "This PC has an ARM64 processor. PocketBridge-Desktop-${VERSION}-win-arm64-setup.exe runs faster on it. Install the x64 build anyway?" /SD IDOK IDOK +3
      SetErrorLevel 4
      Abort
    ${EndIf}
  !endif
  ; An earlier install (any version): upgrade it where it is.
  ReadRegStr $0 HKCU "${UNINSTKEY}" "InstallLocation"
  ${If} $0 != ""
    StrCpy $INSTDIR $0
    ; Keep the earlier choices: autostart off stays off, a desktop shortcut stays.
    ReadRegStr $1 HKCU "${RUNKEY}" "${RUNVALUE}"
    ${If} $1 == ""
      !insertmacro UnselectSection ${SecAutostart}
    ${EndIf}
    ${If} ${FileExists} "$DESKTOP\${APPNAME}.lnk"
      !insertmacro SelectSection ${SecDesktop}
    ${EndIf}
  ${EndIf}
FunctionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecApp} "The app, its Start menu entry and the uninstaller."
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesktop} "A shortcut on the desktop."
  !insertmacro MUI_DESCRIPTION_TEXT ${SecAutostart} "Start PocketBridge Desktop in the tray when you sign in, so the phone always finds this laptop."
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Function un.onInit
  SetShellVarContext current
FunctionEnd

Section "Uninstall"
  SetShellVarContext current
  nsExec::Exec '"$INSTDIR\${EXE}" --quit'
  Pop $0
  Sleep 300
  nsExec::Exec 'taskkill /F /IM "${EXE}"'
  Pop $0
  Sleep 300
  DeleteRegValue HKCU "${RUNKEY}" "${RUNVALUE}"
  Delete "$SMPROGRAMS\${APPNAME}.lnk"
  Delete "$DESKTOP\${APPNAME}.lnk"
  Delete "$INSTDIR\${EXE}"
  Delete "$INSTDIR\WebView2Loader.dll"
  Delete "$INSTDIR\README.txt"
  Delete "$INSTDIR\LICENSE.txt"
  Delete "$INSTDIR\THIRD_PARTY_NOTICES.md"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${UNINSTKEY}"
  ; Settings (%LOCALAPPDATA%\PocketBridgeDesktop: phone pairing, laptop link
  ; token, WebView2 profile) stay unless the user asks to remove them.
  MessageBox MB_YESNO|MB_ICONQUESTION "Also remove PocketBridge Desktop settings (phone pairing and the laptop link)?" /SD IDNO IDNO +2
  RMDir /r "$LOCALAPPDATA\PocketBridgeDesktop"
SectionEnd
