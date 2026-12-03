; SquigMatch Windows installer (Inno Setup 6). Built by packaging/build_installer.py after packaging/build.py:
;   ISCC /DAppVersion=9.0.0 /DFileVersion=9.0.0.0 /DRoot=<repo> packaging\installer.iss  ->  dist\SquigMatch-Setup.exe
;
; Installs for the current user only (no admin prompt) into %LOCALAPPDATA%\Programs\SquigMatch, so the in-app
; updater can replace SquigMatch.exe there without elevation. Settings and caches in %USERPROFILE%\.squigmatch
; are the user's and are left alone on uninstall.

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
#ifndef FileVersion
  #define FileVersion "0.0.0.0"
#endif
#ifndef Root
  #define Root ".."
#endif

[Setup]
AppId={{6C1F3B9E-8A52-4D7B-9E0C-5A1D2F7B3C84}
AppName=SquigMatch
AppVersion={#AppVersion}
AppVerName=SquigMatch {#AppVersion}
AppPublisher=3nz0fred
AppPublisherURL=https://github.com/3nz0fred/squigmatch
AppSupportURL=https://github.com/3nz0fred/squigmatch/issues
AppUpdatesURL=https://github.com/3nz0fred/squigmatch/releases
VersionInfoVersion={#FileVersion}
VersionInfoProductName=SquigMatch
VersionInfoDescription=SquigMatch installer
DefaultDirName={autopf}\SquigMatch
DefaultGroupName=SquigMatch
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir={#Root}\dist
OutputBaseFilename=SquigMatch-Setup
SetupIconFile={#Root}\build\squigmatch.ico
UninstallDisplayIcon={app}\SquigMatch.exe
UninstallDisplayName=SquigMatch
LicenseFile={#Root}\LICENSE
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#Root}\dist\SquigMatch.exe"; DestDir: "{app}"; Flags: ignoreversion
; squigmatch-cli.exe isn't included (it would double the download); it is published on its own
Source: "{#Root}\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion
Source: "{#Root}\THIRD_PARTY_NOTICES.md"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist
Source: "{#Root}\PRIVACY.md"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist

[Icons]
Name: "{group}\SquigMatch"; Filename: "{app}\SquigMatch.exe"
Name: "{group}\Uninstall SquigMatch"; Filename: "{uninstallexe}"
Name: "{autodesktop}\SquigMatch"; Filename: "{app}\SquigMatch.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\SquigMatch.exe"; Description: "{cm:LaunchProgram,SquigMatch}"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
; what the in-app updater may leave next to the exe (SquigMatch.exe.new, SquigMatch.exe.new.part)
Type: files; Name: "{app}\*.new"
Type: files; Name: "{app}\*.part"
