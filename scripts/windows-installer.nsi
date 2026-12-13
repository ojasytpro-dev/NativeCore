Unicode true
!include "MUI2.nsh"
!include "x64.nsh"
!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCore-${VERSION}"
!define START_LINK "$SMPROGRAMS\NativeCore ${VERSION}.lnk"
Name "NativeCore ${VERSION}"
OutFile "${OUTPUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\NativeCore\${VERSION}"
RequestExecutionLevel user
SetCompressor /SOLID lzma
ShowInstDetails show
ShowUninstDetails show
VIProductVersion "${VERSION}.0"
VIAddVersionKey /LANG=1033 "ProductName" "NativeCore"
VIAddVersionKey /LANG=1033 "FileDescription" "NativeCore Windows Setup"
VIAddVersionKey /LANG=1033 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=1033 "FileVersion" "${VERSION}.0"
VIAddVersionKey /LANG=1033 "LegalCopyright" "NativeCore contributors"
!define MUI_ICON "${__FILEDIR__}\..\ui-swing\resources\branding\nativecore.ico"
!define MUI_UNICON "${__FILEDIR__}\..\ui-swing\resources\branding\nativecore.ico"
!define MUI_WELCOMEPAGE_TITLE "Install NativeCore ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT "Set up NativeCore for React Native and Expo development on this PC."
!define MUI_FINISHPAGE_RUN "$INSTDIR\bin\nativecore64.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Launch NativeCore"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!define MUI_ABORTWARNING
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Function .onInit
    ${IfNot} ${RunningX64}
        MessageBox MB_OK|MB_ICONSTOP "NativeCore requires 64-bit Windows." /SD IDOK
        Abort
    ${EndIf}
FunctionEnd

Section "NativeCore"
    SetOutPath "$INSTDIR"
    File /r "${APP_IMAGE}\*"
    WriteUninstaller "$INSTDIR\Uninstall.exe"
    SetOutPath "$INSTDIR\bin"
    CreateShortcut "${START_LINK}" "$INSTDIR\bin\nativecore64.exe" "" "$INSTDIR\bin\nativecore.ico"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "NativeCore ${VERSION}"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "NativeCore"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "URLInfoAbout" "https://github.com/ojasytpro-dev/NativeCore"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${VERSION}"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\bin\nativecore.ico"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
    WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '$\"$INSTDIR\Uninstall.exe$\"'
    WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
    WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
SectionEnd

Section "Uninstall"
    Delete "${START_LINK}"
    DeleteRegKey HKCU "${UNINSTALL_KEY}"
    !include "${UNINSTALL_FILES}"
    Delete "$INSTDIR\Uninstall.exe"
    RMDir "$INSTDIR"
SectionEnd
