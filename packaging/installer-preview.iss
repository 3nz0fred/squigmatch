; Installer of the new (Compose) Windows app while it is a preview, beside the current SquigMatch and never over it:
; its own AppId, name, folder and shortcuts. Built by packaging/build_preview_installer.py.
; The app starts it itself for an update (squigmatch/app_update.py): /SILENT /DIR /WAITSECONDS /RELAUNCH=1.
;
; For the current user only. The app's data (%APPDATA%\SquigMatch) is the user's: neither setup nor uninstall touches it.
; Setup never closes the app, which could be writing to a device: it asks for it to be closed and waits.

#ifndef AppVersion
  #error AppVersion is missing: use packaging/build_preview_installer.py
#endif

[Setup]
AppId={{E2A7C5D4-31B8-4F0E-8D6A-7B94C1F05E26}
AppName=SquigMatch Preview
AppVersion={#AppVersion}
AppVerName=SquigMatch Preview {#AppVersion}
AppPublisher=3nz0fred
AppPublisherURL=https://github.com/3nz0fred/squigmatch
AppSupportURL=https://github.com/3nz0fred/squigmatch/issues
VersionInfoVersion={#FileVersion}
VersionInfoProductName=SquigMatch Preview
; the app compares this with the version it was offered (squigmatch/app_update.py)
VersionInfoProductTextVersion={#AppVersion}
VersionInfoDescription=SquigMatch Preview installer
DefaultDirName={localappdata}\Programs\SquigMatch Preview
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir={#Out}
; the name the app looks for in a release (DESKTOP_ASSET in AboutViewModel.kt)
OutputBaseFilename=SquigMatch-Desktop-Setup
SetupIconFile={#Root}\android\desktop\src\desktopMain\resources\squigmatch.ico
UninstallDisplayIcon={app}\SquigMatch.exe
UninstallDisplayName=SquigMatch Preview {#AppVersion}
LicenseFile={#Root}\LICENSE
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
CloseApplications=no
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[InstallDelete]
; a file an older version had and this one doesn't must not stay behind
; IsPreview checks app\SquigMatch.cfg for each entry, so remove app last.
Type: filesandordirs; Name: "{app}\runtime"; Check: IsPreview
Type: filesandordirs; Name: "{app}\app"; Check: IsPreview

[Files]
Source: "{#App}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#Root}\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion
Source: "{#Root}\THIRD_PARTY_NOTICES.md"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#Root}\PRIVACY.md"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\SquigMatch Preview"; Filename: "{app}\SquigMatch.exe"; AppUserModelID: "SquigMatch.Desktop.Preview"
Name: "{autodesktop}\SquigMatch Preview"; Filename: "{app}\SquigMatch.exe"; Tasks: desktopicon; AppUserModelID: "SquigMatch.Desktop.Preview"

[Run]
Filename: "{app}\SquigMatch.exe"; Description: "{cm:LaunchProgram,SquigMatch Preview}"; Flags: nowait postinstall skipifsilent
; after an update the app started itself
Filename: "{app}\SquigMatch.exe"; Flags: nowait; Check: IsUpdate

[Code]
const
  StillOpen = 'SquigMatch Preview is still open.';

{ This app's folder, not the current SquigMatch's: that one is a single file. }
function IsPreview: Boolean;
begin
  Result := FileExists(ExpandConstant('{app}\app\SquigMatch.cfg'));
end;

function IsUpdate: Boolean;
begin
  Result := ExpandConstant('{param:RELAUNCH|0}') = '1';
end;

{ A program that is running can't be opened for writing. }
function IsRunning(FileName: String): Boolean;
var
  Stream: TFileStream;
begin
  Result := False;
  if not FileExists(FileName) then
    Exit;
  try
    Stream := TFileStream.Create(FileName, fmOpenReadWrite or fmShareExclusive);
    Stream.Free;
  except
    Result := True;
  end;
end;

{ The window, or its engine, which may outlive the window while it finishes writing to a device. }
function AppIsOpen: Boolean;
begin
  Result := IsRunning(ExpandConstant('{app}\SquigMatch.exe')) or
    IsRunning(ExpandConstant('{app}\app\resources\sidecar\squigmatch-sidecar.exe'));
end;

{ False when the app is still open and the user gave up, or a silent run waited /WAITSECONDS (60) for nothing. }
function WaitUntilClosed(Silent: Boolean): Boolean;
var
  Left: Integer;
begin
  Left := StrToIntDef(ExpandConstant('{param:WAITSECONDS|60}'), 60) * 2;
  while AppIsOpen do
  begin
    if Silent then
    begin
      if Left <= 0 then
        Break;
      Left := Left - 1;
      Sleep(500);
    end
    else if MsgBox(StillOpen + #13#10#13#10 + 'Close it, then choose Retry. If it is writing to a device, let it finish first.',
        mbInformation, MB_RETRYCANCEL) = IDCANCEL then
      Break;
  end;
  Result := not AppIsOpen;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if FileExists(ExpandConstant('{app}\SquigMatch.exe')) and not IsPreview then
    Result := 'This folder holds another version of SquigMatch. Nothing was changed.'
  else if not WaitUntilClosed(WizardSilent) then
    Result := StillOpen + ' Nothing was changed. Close it and run this again.';
end;

function InitializeUninstall: Boolean;
begin
  Result := WaitUntilClosed(UninstallSilent);
end;
