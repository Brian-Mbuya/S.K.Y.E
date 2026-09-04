$ErrorActionPreference = "Stop"

$syncScript = Join-Path $PSScriptRoot "sync-android-release.ps1"
$action = New-ScheduledTaskAction -Execute "powershell.exe" -Argument (
    '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $syncScript + '"'
)
$repeatTrigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 5)
$logonTrigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited

$taskParameters = @{
    TaskName = "Jarvis Android release sync"
    Description = "Pulls the latest signed Jarvis APK from the private GitHub release for wireless phone updates."
    Action = $action
    Trigger = @($repeatTrigger, $logonTrigger)
    Settings = $settings
    Principal = $principal
    Force = $true
}
Register-ScheduledTask @taskParameters | Out-Null
