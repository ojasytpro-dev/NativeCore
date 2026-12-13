; Build with scripts\build-installer.ps1. StageDir is the Gradle distribution root.
#ifndef StageDir
  #error StageDir is required
#endif
#ifndef AppVersion
  #define AppVersion "3.0.6"
#endif
#define AppIDString "NativeCore.Studio"
#define NativeDir "plugins\ide-platform\native"

[Setup]
AppId={{8AF91E12-1841-483C-9F2D-57CC958F81D3}
AppName=NativeCore
AppVersion={#AppVersion}
AppPublisher=NativeCore
AppPublisherURL=https://github.com/ojasytpro-dev/NativeCore
VersionInfoVersion={#AppVersion}.0
VersionInfoDescription=NativeCore Setup
VersionInfoProductName=NativeCore
DefaultDirName={autopf}\NativeCore
DefaultGroupName=NativeCore
DisableProgramGroupPage=yes
DisableWelcomePage=no
DisableDirPage=auto
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
WizardStyle=modern
WizardImageFile=assets\wizard-sidebar.bmp
WizardSmallImageFile=assets\wizard-header.bmp
SetupIconFile=assets\nativecore.ico
UninstallDisplayIcon={app}\bin\nativecore.ico
OutputDir=..\dist
OutputBaseFilename=NativeCore-Setup-{#AppVersion}-win64
Compression=lzma2/ultra64
SolidCompression=yes
CloseApplications=force
CloseApplicationsFilter=*.exe,*.dll
RestartApplications=no
ChangesEnvironment=yes
ChangesAssociations=yes
UninstallDisplayName=NativeCore

[Tasks]
Name: desktopicon; Description: "Create a desktop shortcut"; GroupDescription: "Shortcuts"
Name: addcontextmenu; Description: "Add ""Open with NativeCore"" to File Explorer"; GroupDescription: "Developer tools"
Name: addtopath; Description: "Add the nativecore command to PATH (restart terminals to use it)"; GroupDescription: "Developer tools"
Name: associatefiles; Description: "List NativeCore under Open with for TSX, TS, JSX and JS files"; GroupDescription: "Developer tools"; Flags: unchecked

[Files]
Source: "{#StageDir}\*"; DestDir: "{app}"; Excludes: "\bin\nativecore.ico"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "assets\nativecore.ico"; DestDir: "{app}\bin"; Flags: ignoreversion
Source: "bin\nativecore.cmd"; DestDir: "{app}\bin"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\NativeCore"; Filename: "{app}\bin\nativecore-launcher.exe"; WorkingDir: "{app}"; IconFilename: "{app}\bin\nativecore.ico"; AppUserModelID: "{#AppIDString}"
Name: "{autodesktop}\NativeCore"; Filename: "{app}\bin\nativecore-launcher.exe"; WorkingDir: "{app}"; IconFilename: "{app}\bin\nativecore.ico"; AppUserModelID: "{#AppIDString}"; Tasks: desktopicon

[Registry]
; Delete only our own verbs if a user deselects integration on upgrade.
#define Verb "Software\Classes\*\shell\NativeCore"
#define FolderVerb "Software\Classes\Directory\shell\NativeCore"
#define BackgroundVerb "Software\Classes\Directory\Background\shell\NativeCore"
#define OpenWith "Software\Classes\Applications\nativecore-launcher.exe"
Root: HKA; Subkey: "{#Verb}"; Flags: deletekey; Tasks: not addcontextmenu
Root: HKA; Subkey: "{#FolderVerb}"; Flags: deletekey; Tasks: not addcontextmenu
Root: HKA; Subkey: "{#BackgroundVerb}"; Flags: deletekey; Tasks: not addcontextmenu
Root: HKA; Subkey: "{#Verb}"; ValueType: string; ValueData: "Open with NativeCore"; Flags: uninsdeletekey; Tasks: addcontextmenu
Root: HKA; Subkey: "{#Verb}"; ValueType: string; ValueName: "Icon"; ValueData: "{app}\bin\nativecore.ico"; Tasks: addcontextmenu
Root: HKA; Subkey: "{#Verb}\command"; ValueType: string; ValueData: """{app}\bin\nativecore-launcher.exe"" ""%1"""; Tasks: addcontextmenu
Root: HKA; Subkey: "{#FolderVerb}"; ValueType: string; ValueData: "Open with NativeCore"; Flags: uninsdeletekey; Tasks: addcontextmenu
Root: HKA; Subkey: "{#FolderVerb}"; ValueType: string; ValueName: "Icon"; ValueData: "{app}\bin\nativecore.ico"; Tasks: addcontextmenu
Root: HKA; Subkey: "{#FolderVerb}\command"; ValueType: string; ValueData: """{app}\bin\nativecore-launcher.exe"" ""%1"""; Tasks: addcontextmenu
Root: HKA; Subkey: "{#BackgroundVerb}"; ValueType: string; ValueData: "Open with NativeCore"; Flags: uninsdeletekey; Tasks: addcontextmenu
Root: HKA; Subkey: "{#BackgroundVerb}"; ValueType: string; ValueName: "Icon"; ValueData: "{app}\bin\nativecore.ico"; Tasks: addcontextmenu
Root: HKA; Subkey: "{#BackgroundVerb}\command"; ValueType: string; ValueData: """{app}\bin\nativecore-launcher.exe"" ""%V"""; Tasks: addcontextmenu
; SupportedTypes leaves every extension default and UserChoice untouched.
Root: HKA; Subkey: "{#OpenWith}"; Flags: deletekey; Tasks: not associatefiles
Root: HKA; Subkey: "{#OpenWith}"; ValueType: string; ValueName: "FriendlyAppName"; ValueData: "NativeCore"; Flags: uninsdeletekey; Tasks: associatefiles
Root: HKA; Subkey: "{#OpenWith}\shell\open\command"; ValueType: string; ValueData: """{app}\bin\nativecore-launcher.exe"" ""%1"""; Tasks: associatefiles
Root: HKA; Subkey: "{#OpenWith}\SupportedTypes"; ValueType: string; ValueName: ".tsx"; ValueData: ""; Tasks: associatefiles
Root: HKA; Subkey: "{#OpenWith}\SupportedTypes"; ValueType: string; ValueName: ".ts"; ValueData: ""; Tasks: associatefiles
Root: HKA; Subkey: "{#OpenWith}\SupportedTypes"; ValueType: string; ValueName: ".jsx"; ValueData: ""; Tasks: associatefiles
Root: HKA; Subkey: "{#OpenWith}\SupportedTypes"; ValueType: string; ValueName: ".js"; ValueData: ""; Tasks: associatefiles

[UninstallDelete]
Type: files; Name: "{app}\current-version"
Type: filesandordirs; Name: "{app}\versions"
Type: filesandordirs; Name: "{app}\staged-update"

[Run]
Filename: "{app}\bin\nativecore-launcher.exe"; Description: "Launch NativeCore"; Flags: nowait postinstall skipifsilent runasoriginaluser

[Code]
const
  PathOwner = 'Software\NativeCore\Installer';

function IsOurBin(Part, Bin: String): Boolean;
begin
  Part := RemoveQuotes(Trim(Part));
  StringChangeEx(Part, '/', '\', True);
  Result := CompareText(RemoveBackslashUnlessRoot(Part), Bin) = 0;
end;

procedure UpdatePath(Adding: Boolean);
var
  OldValue, NewValue, Part, Bin, Owned: String;
  I, First: Integer;
  Found, Kept: Boolean;
begin
  Bin := ExpandConstant('{app}\bin');
  RegQueryStringValue(HKCU, PathOwner, 'Bin', Owned);
  if not Adding and (CompareText(Owned, Bin) <> 0) then Exit;
  if RegValueExists(HKCU, 'Environment', 'Path') and
     not RegQueryStringValue(HKCU, 'Environment', 'Path', OldValue) then
    RaiseException('Cannot read the user PATH. No changes were made.');
  First := 1;
  Found := False;
  Kept := False;
  NewValue := '';
  for I := 1 to Length(OldValue) + 1 do begin
    if (I > Length(OldValue)) or (OldValue[I] = ';') then begin
      Part := Copy(OldValue, First, I - First);
      First := I + 1;
      if IsOurBin(Part, Bin) then
        Found := True
      else begin
        if Kept then NewValue := NewValue + ';';
        NewValue := NewValue + Part;
        Kept := True;
      end;
    end;
  end;
  if Adding then begin
    if Found then Exit;
    NewValue := OldValue;
    if (NewValue <> '') and (NewValue[Length(NewValue)] <> ';') then
      NewValue := NewValue + ';';
    NewValue := NewValue + Bin;
  end;
  if (NewValue <> OldValue) and
     not RegWriteExpandStringValue(HKCU, 'Environment', 'Path', NewValue) then
    RaiseException('Could not update the user PATH.');
  if Adding then
    RegWriteStringValue(HKCU, PathOwner, 'Bin', Bin)
  else begin
    RegDeleteValue(HKCU, PathOwner, 'Bin');
    RegDeleteKeyIfEmpty(HKCU, PathOwner);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then UpdatePath(WizardIsTaskSelected('addtopath'));
end;

// Setup uses Windows Restart Manager. Uninstall has no CloseApplications pass.
// Match absolute paths so other IDE versions and unrelated core servers survive.
procedure CloseInstalledProcesses;
var
  Locator, Service, Processes, Item: Variant;
  I: Integer;
  Image, Native: String;
begin
  Native := ExpandConstant('{app}\{#NativeDir}\');
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Service := Locator.ConnectServer('.', 'root\cimv2');
    Processes := Service.ExecQuery('SELECT * FROM Win32_Process WHERE Name="nativecore64.exe" OR Name="core-server.exe" OR Name="nativecore-engine.exe" OR Name="nativecore-predictor.exe"');
    for I := Processes.Count - 1 downto 0 do begin
      Item := Processes.ItemIndex(I);
      if not VarIsNull(Item.ExecutablePath) then begin
        Image := Item.ExecutablePath;
        if (CompareText(Image, ExpandConstant('{app}\bin\nativecore64.exe')) = 0) or
           (CompareText(Image, Native + 'core-server.exe') = 0) or
           (CompareText(Image, Native + 'nativecore-engine.exe') = 0) or
           (CompareText(Image, Native + 'nativecore-predictor.exe') = 0) then
          Item.Terminate(0);
      end;
    end;
  except
    Log('Unable to close NativeCore automatically: ' + GetExceptionMessage);
  end;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Settings: String;
begin
  if CurUninstallStep = usUninstall then begin
    CloseInstalledProcesses;
    UpdatePath(False);
  end;
  if CurUninstallStep = usPostUninstall then begin
    Settings := GetEnv('USERPROFILE');
    if (Settings = '') or UninstallSilent then Exit;
    Settings := AddBackslash(Settings) + '.nativecore';
    if DirExists(Settings) and
       (MsgBox('Also permanently delete all settings, themes and local data in ' +
        Settings + '? Choose No to keep them.', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES) then
      if not DelTree(Settings, True, True, True) then
        MsgBox('Some files could not be removed from ' + Settings, mbInformation, MB_OK);
  end;
end;
