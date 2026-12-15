# SPDX-License-Identifier: GPL-3.0-or-later
# Fallback installer if right-click -> "Install" on the .scr doesn't do what
# you want (e.g. you'd rather not have it copied into System32). Sets the
# active screensaver via the registry instead — no admin rights needed,
# HKCU only.
#
# Usage: .\install.ps1 -ScrPath "C:\path\to\matrixrain.scr" [-WaitMinutes 10]
#
# This does NOT touch "On resume, display logon screen" — leave that set
# yourself in Settings -> Personalization -> Lock screen -> Screen saver
# settings. That's the real security boundary; this script only wires up
# the decorative screensaver, same as macos/idle_watcher.py does on the Mac
# side.

param(
    [Parameter(Mandatory = $true)]
    [string]$ScrPath,

    [ValidateRange(1, 120)]
    [int]$WaitMinutes = 10
)

# -LiteralPath, not the default -Path: a folder/file name containing [ or ]
# would otherwise be parsed as a wildcard and silently fail to match.
if (-not (Test-Path -LiteralPath $ScrPath)) {
    Write-Error "File not found: $ScrPath"
    exit 1
}

if (-not $ScrPath.ToLower().EndsWith(".scr")) {
    # Windows silently ignores SCRNSAVE.EXE if it doesn't end in .scr — this
    # is an easy mistake since the README has you rename a .exe to .scr by hand.
    Write-Error "ScrPath must end in .scr (Windows ignores SCRNSAVE.EXE otherwise): $ScrPath"
    exit 1
}

$resolved = (Resolve-Path -LiteralPath $ScrPath).Path
$key = "HKCU:\Control Panel\Desktop"

Set-ItemProperty -Path $key -Name "SCRNSAVE.EXE" -Value $resolved
Set-ItemProperty -Path $key -Name "ScreenSaveActive" -Value "1"
Set-ItemProperty -Path $key -Name "ScreenSaveTimeOut" -Value ([string]($WaitMinutes * 60))

# Registry writes alone don't take effect in the already-running session —
# confirmed by testing (waited 15+ min, nothing happened until this API call
# or a reboot). SystemParametersInfo notifies the live session immediately
# for the active-flag and timeout ONLY — there is no SPI action for
# SCRNSAVE.EXE itself, so a *new* executable path still won't actually run
# until you sign out and back in (or reboot); see windows/README.md.
if (-not ([System.Management.Automation.PSTypeName]"MatrixRainSPI").Type) {
    Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public class MatrixRainSPI {
    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Auto)]
    public static extern bool SystemParametersInfo(uint uiAction, uint uiParam, string pvParam, uint fWinIni);
}
"@
}
$SPI_SETSCREENSAVEACTIVE = 0x0011
$SPI_SETSCREENSAVETIMEOUT = 0x000F
$SPIF_UPDATEINIFILE_SENDCHANGE = 3
[MatrixRainSPI]::SystemParametersInfo($SPI_SETSCREENSAVEACTIVE, 1, $null, $SPIF_UPDATEINIFILE_SENDCHANGE) | Out-Null
[MatrixRainSPI]::SystemParametersInfo($SPI_SETSCREENSAVETIMEOUT, ($WaitMinutes * 60), $null, $SPIF_UPDATEINIFILE_SENDCHANGE) | Out-Null

Write-Host "Installed: $resolved"
Write-Host "Wait time: $WaitMinutes minute(s)"
Write-Host ""
Write-Host "If this is a NEW screensaver executable (not just a changed wait time),"
Write-Host "sign out and back in for Windows to actually start using it."
Write-Host ""
Write-Host "Reminder: check Settings -> Personalization -> Lock screen -> Screen saver settings"
Write-Host "and tick 'On resume, display logon screen' yourself -- this script does not touch it."
