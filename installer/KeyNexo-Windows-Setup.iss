; KeyNexo+ Windows Receiver Installer Script (Inno Setup 6) — Version 1.0.0
; Brand: KeyNexo+ | Developer: Savage Studio | Creator: Fredy Soto
; Build command (once Inno Setup 6 is installed):
;   "C:\Program Files (x86)\Inno Setup 6\ISCC.exe" installer\KeyNexo-Windows-Setup.iss

#define MyAppName "KeyNexo+ Windows Receiver"
#define MyAppVersion "1.0.0"
#define MyAppPublisher "Savage Studio — Fredy Soto"
#define MyAppURL "mailto:keynexostudio@gmail.com"
#define MyAppExeName "AndroidRemote.Receiver.exe"
#define PublishDir "..\Releases\KeyNexo-v1.0.0\windows-receiver-win-x64"

[Setup]
; Stable GUID for upgrade continuity without duplicate installations
AppId={{8F4C7E21-6A9B-4D3E-9C12-5B7A1E4F9D01}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName=KeyNexo+ v{#MyAppVersion} (Windows Receiver)
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}
DefaultDirName={autopf}\KeyNexo+
DefaultGroupName=KeyNexo+
AllowNoIcons=yes
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir=..\Releases\KeyNexo-v1.0.0
OutputBaseFilename=KeyNexo-Windows-Setup-v{#MyAppVersion}
LicenseFile=..\docs\legal\EULA-ES.txt
SetupIconFile=..\docs\branding\installer\keynexo_installer_icon.ico
WizardImageFile=..\docs\branding\installer\savage_studio_wizard_164x314.bmp
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
UninstallDisplayIcon={app}\{#MyAppExeName}
UninstallDisplayName={#MyAppName} v{#MyAppVersion}
CloseApplications=yes
RestartApplications=no
; Never force a Windows restart
AlwaysRestart=no

[Languages]
Name: "spanish"; MessagesFile: "compiler:Languages\Spanish.isl"; LicenseFile: "..\docs\legal\EULA-ES.txt"
Name: "english"; MessagesFile: "compiler:Default.isl"; LicenseFile: "..\docs\legal\EULA-EN.txt"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#PublishDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\LICENSES-THIRD-PARTY.md"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\docs\legal\EULA-ES.txt"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\docs\legal\EULA-EN.txt"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\KeyNexo+ Windows Receiver"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\{#MyAppExeName}"
Name: "{group}\{cm:UninstallProgram,KeyNexo+}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\KeyNexo+"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,KeyNexo+ Windows Receiver}"; Flags: nowait postinstall skipifsilent
