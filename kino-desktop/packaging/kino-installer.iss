; Kino Desktop — Windows x64 Installer Script (Inno Setup 6)
#define MyAppName "Kino"
#define MyAppVersion "1.2.1"
#define MyAppPublisher "Kino"
#define MyAppExeName "Kino.exe"

[Setup]
AppId={{B9E24C6F-5C9B-4E82-9A3E-7F61C2C8E144}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
AllowNoIcons=yes
LicenseFile=..\LICENSE
InfoBeforeFile=..\README-FRIENDS.txt
OutputDir={#OutputDir}
OutputBaseFilename=Kino-Setup-v{#MyAppVersion}-x64
SetupIconFile=..\src\main\resources\icons\kino.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
CloseApplications=force
CloseApplicationsFilter=*.exe,*.dll
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a &desktop shortcut"; GroupDescription: "Additional shortcuts:"
Name: "openwith"; Description: "Add ""Open with Kino"" to File Explorer right-click menu (keeps your current default player)"; GroupDescription: "Windows integration:"
Name: "torrenthandler"; Description: "Register Kino as a magnet: and .torrent handler in Windows Default Apps (per-user)"; GroupDescription: "Windows integration:"

[InstallDelete]
; Purge previous build JARs, runtime, and native DLLs before copying new build so stale JARs can never linger.
; Never touches %APPDATA%\Kino (library DB, watch history, settings, or downloads).
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"
Type: filesandordirs; Name: "{app}\licenses"
Type: files; Name: "{app}\libmpv-2.dll"
Type: files; Name: "{app}\libtorrent4j.dll"

[Files]
Source: "{#StageDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{group}\Read Me"; Filename: "{app}\README-FRIENDS.txt"
Name: "{group}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Registry]
; Optional "Open with Kino" HKCU registration — never hijacks user defaults
Root: HKCU; Subkey: "Software\Classes\Kino.VideoFile"; ValueType: string; ValueName: ""; ValueData: "Kino Video"; Flags: uninsdeletekey; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\Kino.VideoFile\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"",0"; Flags: uninsdeletekey; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\Kino.VideoFile\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" ""%1"""; Flags: uninsdeletekey; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\Applications\Kino.exe"; ValueType: string; ValueName: "FriendlyAppName"; ValueData: "Kino"; Flags: uninsdeletekey; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\Applications\Kino.exe\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" ""%1"""; Flags: uninsdeletekey; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mkv\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mp4\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.avi\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.webm\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mov\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.m4v\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.ts\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.m2ts\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mts\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.wmv\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.flv\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mpg\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.mpeg\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.vob\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.ogv\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.3gp\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.rmvb\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith
Root: HKCU; Subkey: "Software\Classes\.divx\OpenWithProgids"; ValueType: string; ValueName: "Kino.VideoFile"; ValueData: ""; Flags: uninsdeletevalue; Tasks: openwith

; Optional HKCU magnet: and .torrent handler registration via RegisteredApplications Capabilities (never touches UserChoice)
Root: HKCU; Subkey: "Software\Classes\Kino.Magnet"; ValueType: string; ValueName: ""; ValueData: "URL:Magnet Protocol"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Magnet\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"",0"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Magnet\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" ""%1"""; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Torrent"; ValueType: string; ValueName: ""; ValueData: "BitTorrent File"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Torrent\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"",0"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\Kino.Torrent\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" ""%1"""; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Classes\.torrent\OpenWithProgids"; ValueType: string; ValueName: "Kino.Torrent"; ValueData: ""; Flags: uninsdeletevalue; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Kino\Capabilities"; ValueType: string; ValueName: "ApplicationName"; ValueData: "Kino"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Kino\Capabilities"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "Offline media player with built-in BitTorrent downloads"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Kino\Capabilities\URLAssociations"; ValueType: string; ValueName: "magnet"; ValueData: "Kino.Magnet"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\Kino\Capabilities\FileAssociations"; ValueType: string; ValueName: ".torrent"; ValueData: "Kino.Torrent"; Flags: uninsdeletekey; Tasks: torrenthandler
Root: HKCU; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "Kino"; ValueData: "Software\Kino\Capabilities"; Flags: uninsdeletevalue; Tasks: torrenthandler

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "Launch {#MyAppName}"; Flags: nowait postinstall skipifsilent

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  { Ensure any running Kino.exe (including tray/background downloads instance) exits before replacing files. }
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /IM Kino.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(400);
  Result := '';
end;
