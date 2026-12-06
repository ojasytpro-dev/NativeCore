Unicode true
!include "MUI2.nsh"
Name "NativeCore ${VERSION}"
Icon "${__FILEDIR__}\..\ui-swing\resources\branding\nativecore.ico"
UninstallIcon "${__FILEDIR__}\..\ui-swing\resources\branding\nativecore.ico"
OutFile "${OUTPUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\NativeCore"
RequestExecutionLevel user
SetCompressor /SOLID lzma
VIProductVersion "${VERSION}.0"
VIAddVersionKey /LANG=1033 "ProductName" "NativeCore"
VIAddVersionKey /LANG=1033 "FileDescription" "NativeCore Windows Setup"
VIAddVersionKey /LANG=1033 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=1033 "FileVersion" "${VERSION}.0"
VIAddVersionKey /LANG=1033 "LegalCopyright" "NativeCore contributors"
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section "NativeCore"
    SetOutPath "$INSTDIR"
    File /r "${APP_IMAGE}\*"
    WriteUninstaller "$INSTDIR\Uninstall.exe"
    CreateShortcut "$SMPROGRAMS\NativeCore.lnk" "$INSTDIR\bin\nativecore64.exe" "" "$INSTDIR\bin\nativecore.ico"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "DisplayName" "NativeCore ${VERSION}"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "DisplayVersion" "${VERSION}"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "DisplayIcon" "$INSTDIR\bin\nativecore.ico"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "InstallLocation" "$INSTDIR"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "UninstallString" '$\"$INSTDIR\Uninstall.exe$\"'
    WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "NoModify" 1
    WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing" "NoRepair" 1
SectionEnd

Section "Uninstall"
    Delete "$SMPROGRAMS\NativeCore.lnk"
    DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NativeCoreSwing"
    !include "${UNINSTALL_FILES}"
    Delete "$INSTDIR\Uninstall.exe"
    RMDir "$INSTDIR"
SectionEnd
