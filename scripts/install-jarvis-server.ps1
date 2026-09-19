# Registers the host-run Jarvis API as a logon task, so the Dell serves the
# phone whether or not anyone has a terminal open. Runs as the current user,
# no elevation. Remove with:  Unregister-ScheduledTask -TaskName "Jarvis server"
#
# Pair with `tailscale serve --bg 8000` once, so https://<dell>.<tailnet>.ts.net
# reaches it from the phone. See run-jarvis-server.ps1 for what the task runs.
$ErrorActionPreference = "Stop"

$runScript = Join-Path $PSScriptRoot "run-jarvis-server.ps1"
$action = New-ScheduledTaskAction -Execute "powershell.exe" -Argument (
    '-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + $runScript + '"'
)
$logonTrigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
# Restart the API if it dies (a power cut mid-write, an unhandled crash);
# never let two copies run at once.
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -RestartCount 10 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew `
    -ExecutionTimeLimit ([TimeSpan]::Zero)
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited

$taskParameters = @{
    TaskName = "Jarvis server"
    Description = "Serves the Jarvis API on 127.0.0.1:8000 for Tailscale Serve to expose to the phone."
    Action = $action
    Trigger = $logonTrigger
    Settings = $settings
    Principal = $principal
    Force = $true
}
Register-ScheduledTask @taskParameters | Out-Null
Start-ScheduledTask -TaskName "Jarvis server"
"Registered and started 'Jarvis server'. Log: server\logs\server.log"
