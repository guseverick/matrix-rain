; SPDX-License-Identifier: GPL-3.0-or-later
; Inno Setup script for Matrix Rain — packages the PyInstaller --onedir build
; (dist\matrixrain\, see windows/README.md for how that's built) into a real
; installer wizard with an uninstaller.
;
; Build: "C:\Program Files (x86)\Inno Setup 6\ISCC.exe" windows\setup.iss
; (run from the repo root — Source paths below are relative to this .iss
; file's own location per Inno's default, but SourceDir below anchors them
; at the repo root instead so "dist\matrixrain\*" resolves correctly).
;
; PrivilegesRequired=lowest: matches this project's existing philosophy (see
; windows/install.ps1's own comment) — HKCU-only, no admin rights needed
; either to install the app or to activate it as the screensaver.

#define MyAppName "Matrix Rain"
#define MyAppVersion "1.0"
#define MyAppPublisher "Black Triangle"
#define MyAppExeName "matrixrain.scr"

[Setup]
AppId={{7F3C9A1E-4B2D-4E6F-9A8C-1D2E3F4A5B6C}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={userappdata}\MatrixRain
DefaultGroupName=Matrix Rain
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
SourceDir=..
OutputDir=windows\installer_output
OutputBaseFilename=MatrixRainSetup
Compression=lzma
SolidCompression=yes
WizardStyle=modern
UninstallDisplayIcon={app}\{#MyAppExeName}
ArchitecturesInstallIn64BitMode=x64compatible

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Files]
Source: "dist\matrixrain\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{group}\Matrix Rain — Settings"; Filename: "{app}\{#MyAppExeName}"; Parameters: "/c"
Name: "{group}\Matrix Rain — Preview"; Filename: "{app}\{#MyAppExeName}"; Parameters: "/s"
Name: "{group}\Uninstall Matrix Rain"; Filename: "{uninstallexe}"

[Registry]
; Same three values as windows/install.ps1 sets by hand — mirrors that
; script's own registry choices (HKCU\Control Panel\Desktop, no admin).
Root: HKCU; Subkey: "Control Panel\Desktop"; ValueType: string; ValueName: "SCRNSAVE.EXE"; ValueData: "{app}\{#MyAppExeName}"
Root: HKCU; Subkey: "Control Panel\Desktop"; ValueType: string; ValueName: "ScreenSaveActive"; ValueData: "1"
Root: HKCU; Subkey: "Control Panel\Desktop"; ValueType: string; ValueName: "ScreenSaveTimeOut"; ValueData: "600"

[Run]
Filename: "{app}\{#MyAppExeName}"; Parameters: "/c"; Description: "Открыть настройки Matrix Rain"; Flags: postinstall nowait skipifsilent unchecked

[Code]
// Only remove SCRNSAVE.EXE on uninstall if it still points at THIS install —
// if the user later switched to a different screensaver, that already
// overwrote this value, and blindly deleting it on uninstall would wipe out
// their new choice instead of just cleaning up after this one.
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  CurrentValue: String;
begin
  if CurUninstallStep = usUninstall then
  begin
    if RegQueryStringValue(HKCU, 'Control Panel\Desktop', 'SCRNSAVE.EXE', CurrentValue) then
    begin
      if CurrentValue = ExpandConstant('{app}\{#MyAppExeName}') then
        RegDeleteValue(HKCU, 'Control Panel\Desktop', 'SCRNSAVE.EXE');
    end;
  end;
end;
