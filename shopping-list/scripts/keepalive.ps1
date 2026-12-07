# Keeps a free Supabase project from pausing (it pauses after 7 days without activity).
#
# Register a daily scheduled task (run once in PowerShell, with your values):
#   $a = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument '-NoProfile -WindowStyle Hidden -File "C:\path\to\keepalive.ps1" -Url https://abcdefghijkl.supabase.co -Key sb_publishable_xxx'
#   Register-ScheduledTask -TaskName 'Supabase keep-alive' -Action $a -Trigger (New-ScheduledTaskTrigger -Daily -At 9:17am) -Settings (New-ScheduledTaskSettingsSet -StartWhenAvailable)
#
# -StartWhenAvailable runs a missed ping as soon as the PC is next on.
param(
    [Parameter(Mandatory = $true)][string]$Url,
    [Parameter(Mandatory = $true)][string]$Key
)

$log = Join-Path $env:LOCALAPPDATA 'supabase-keepalive.log'
for ($attempt = 1; $attempt -le 3; $attempt++) {
    try {
        $r = Invoke-RestMethod -Method Post -Uri ($Url.TrimEnd('/') + '/rest/v1/rpc/ping') `
            -Headers @{ apikey = $Key } -ContentType 'application/json' -Body '{}' -TimeoutSec 30
        Add-Content $log "$(Get-Date -Format o) ok $r"
        exit 0
    } catch {
        Start-Sleep -Seconds (60 * $attempt)
    }
}
Add-Content $log "$(Get-Date -Format o) ping failed: is the project paused? Restore it from the Supabase dashboard."
exit 1
