# The "Skye" desktop shortcut on the Dell (2026-11-03; Brave at Brian's word, 11-04): /skye in its
# own Brave app window, no tabs or address bar. Running it again just rewrites the shortcut.
$brave = "$env:ProgramFiles\BraveSoftware\Brave-Browser\Application\brave.exe"
if (-not (Test-Path $brave)) { throw "Brave not found at $brave" }
$link = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Desktop')) 'Skye.lnk'))
$link.TargetPath = $brave
$link.Arguments = '--app=http://localhost:8000/skye --window-size=1280,860'
$link.Description = 'Skye: what the P4 is doing, and a line to steer her'
$link.IconLocation = "$brave,0"
$link.Save()
Write-Output "Shortcut written: $($link.FullName)"
