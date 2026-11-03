# The "Skye" desktop shortcut on the Dell (2026-11-03): /skye in its own Edge app window, no tabs
# or address bar. Run once in a normal PowerShell; running it again just rewrites the shortcut.
$edge = @("${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe",
          "$env:ProgramFiles\Microsoft\Edge\Application\msedge.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $edge) { throw "Microsoft Edge not found" }
$link = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Desktop')) 'Skye.lnk'))
$link.TargetPath = $edge
$link.Arguments = '--app=http://localhost:8000/skye --window-size=1280,860'
$link.Description = 'Skye: what the P4 is doing, and a line to steer her'
$link.IconLocation = "$edge,0"
$link.Save()
Write-Output "Shortcut written: $($link.FullName)"
