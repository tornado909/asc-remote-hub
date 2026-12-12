# ASC Remote Hub Windows tray supervisor. STA Windows PowerShell,
# launched hidden through launch_tray_windows.vbs (no console window).
$ErrorActionPreference = 'Stop'
$script:TrayDiagnostics = Join-Path $env:LOCALAPPDATA 'ASC-Remote-Hub\logs\tray-supervisor.log'
function Write-TrayDiagnostic {
    param([string]$Message)
    try {
        $directory = Split-Path -Parent $script:TrayDiagnostics
        New-Item -ItemType Directory -Path $directory -Force -ErrorAction Stop | Out-Null
        $line = ([datetime]::UtcNow.ToString('o')) + ' ' + ($Message -replace '[\r\n]+',' ')
        Add-Content -LiteralPath $script:TrayDiagnostics -Value $line -Encoding UTF8 -ErrorAction Stop
    } catch {
        # The supervisor must never die merely because diagnostic logging failed.
    }
}
trap {
    $errorText = $_.Exception.GetType().Name + ': ' + $_.Exception.Message
    Write-TrayDiagnostic ('FATAL line ' + $_.InvocationInfo.ScriptLineNumber + ' ' + $errorText)
    try { [Console]::Error.WriteLine('ASC Remote Hub tray failed: ' + $errorText) } catch {}
    exit 1
}
Write-TrayDiagnostic 'START tray supervisor'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$Config = Join-Path $env:APPDATA 'ASC-Remote-Hub\agent.json'
if (-not (Test-Path -LiteralPath $Config)) { throw "Device is not enrolled: $Config" }
$VenvPython = Join-Path $PSScriptRoot '..\.venv\Scripts\python.exe'
$Python = if (Test-Path -LiteralPath $VenvPython) {
    (Resolve-Path -LiteralPath $VenvPython).Path
} else {
    (Get-Command python.exe -ErrorAction Stop).Source
}
$Worker = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\client\bridge.py')).Path
$Logs = Join-Path $env:LOCALAPPDATA 'ASC-Remote-Hub\logs'
New-Item -ItemType Directory -Path $Logs -Force | Out-Null
$OutLog = Join-Path $Logs 'agent.stdout.log'
$ErrLog = Join-Path $Logs 'agent.stderr.log'
$SavedConfig = Get-Content -LiteralPath $Config -Raw -Encoding UTF8 | ConvertFrom-Json
$script:HubUrl = $SavedConfig.hub_url
$script:DeviceId = $SavedConfig.device_id
$script:ReadyPath = Join-Path $Logs 'agent.ready.json'
$script:LastTrayStatus = ''
$script:EverConnected = $false
$ParsedHub = [System.Uri]$script:HubUrl
if ($ParsedHub.Scheme -ne 'https' -or $ParsedHub.AbsolutePath -ne '/') {
    throw 'Invalid HTTPS hub URL in agent configuration'
}
$script:WorkerProcess = $null
$script:LastLaunch = [datetime]::MinValue
$script:Stopping = $false
$script:Tray = New-Object System.Windows.Forms.NotifyIcon
$script:TrayIconResource = $null
$script:TrayIconPath = Join-Path $PSScriptRoot 'asc-remote-hub.ico'
if (Test-Path -LiteralPath $script:TrayIconPath) {
    try {
        $script:TrayIconResource = [System.Drawing.Icon]::new($script:TrayIconPath)
        $script:Tray.Icon = $script:TrayIconResource
    } catch {
        Write-TrayDiagnostic ('WARNING icon fallback: ' + $_.Exception.GetType().Name)
        $script:Tray.Icon = [System.Drawing.SystemIcons]::Application
    }
} else {
    $script:Tray.Icon = [System.Drawing.SystemIcons]::Application
}
$script:Tray.Text = 'ASC Remote Hub Agent'
$Menu = New-Object System.Windows.Forms.ContextMenuStrip
$OpenItem = $Menu.Items.Add('Открыть хаб')
$RestartItem = $Menu.Items.Add('Перезапустить агент')
$AddHubItem = $Menu.Items.Add('Добавить хаб')
$ListHubItem = $Menu.Items.Add('Хабы')
$Menu.Items.Add('-') | Out-Null
$UnpairItem = $Menu.Items.Add('Отвязать от хаба...')
$UninstallItem = $Menu.Items.Add('Удалить ASC Remote Hub...')
$GameMenu = New-Object System.Windows.Forms.ToolStripMenuItem('ASC Game Agent (canary)')
[void]$Menu.Items.Add($GameMenu)
$GameEnabledItem = New-Object System.Windows.Forms.ToolStripMenuItem('Включить Game Agent')
$GameGpuTestItem = New-Object System.Windows.Forms.ToolStripMenuItem('Разрешить GPU-самотест')
$GameCaptureItem = New-Object System.Windows.Forms.ToolStripMenuItem('Разрешить запрос захвата окна')
[void]$GameMenu.DropDownItems.Add($GameEnabledItem)
[void]$GameMenu.DropDownItems.Add($GameGpuTestItem)
[void]$GameMenu.DropDownItems.Add($GameCaptureItem)
$Menu.Items.Add('-') | Out-Null
$AboutItem = $Menu.Items.Add('Сведения')
$ExitItem = $Menu.Items.Add('Выход')
$script:Tray.ContextMenuStrip = $Menu

function Set-TrayStatus {
    param([string]$Status)
    if ($script:LastTrayStatus -ne $Status) {
        $script:Tray.Text = "ASC Remote Hub Agent ($Status)"
        $script:LastTrayStatus = $Status
        Write-TrayDiagnostic ('Status: ' + $Status)
    }
}
function Refresh-AgentStatus {
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000.0
    $started = ([DateTimeOffset]$script:LastLaunch).ToUnixTimeMilliseconds() / 1000.0
    try {
        $hubsReport=Get-Content -LiteralPath (Join-Path $Logs 'hubs.status.json') -Raw -Encoding UTF8 | ConvertFrom-Json
        if ([double]$hubsReport.updated_at -ge ($started - 1.0) -and ($now-[double]$hubsReport.updated_at) -le 10) {
            $hubs=@($hubsReport.hubs)
            if($hubs.Count -ne 1 -or ($hubs.Count -eq 1 -and $hubs[0].hub -ne $script:HubUrl)){
                $connected=@($hubs | Where-Object {$_.state -eq 'online'}).Count
                Set-TrayStatus ("Хабы: {0}/{1}" -f $connected,$hubs.Count)
                return
            }
        }
    } catch {}
    try {
        $report = Get-Content -LiteralPath $script:ReadyPath -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json
        $age = $now - [double]$report.connected_at
        if ($report.device_id -eq $script:DeviceId -and
            [double]$report.connected_at -ge ($started - 1.0) -and
            $age -ge -2 -and $age -le 45 -and
            (Get-Process -Id ([int]$report.pid) -ErrorAction SilentlyContinue)) {
            $script:EverConnected = $true
            Set-TrayStatus 'Подключён'
            return
        }
    } catch {}
    if (-not $script:EverConnected -and ($now - $started) -le 45) {
        Set-TrayStatus 'Запускается'
    } else {
        Set-TrayStatus 'Нет связи'
    }
}
function Start-AgentWorker {
    if ($script:Stopping) { return }
    if ($null -ne $script:WorkerProcess) {
        try {
            if (-not $script:WorkerProcess.HasExited) { return }
        } catch {}
    }
    $script:LastLaunch = [datetime]::UtcNow
    $script:EverConnected = $false
    $args = '"{0}" run --config "{1}"' -f $Worker, $Config
    # Redirect output to files, preventing any visible worker terminal.
    Write-TrayDiagnostic 'Launching background Python worker'
    $script:WorkerProcess = Start-Process -FilePath $Python -ArgumentList $args -WindowStyle Hidden -RedirectStandardOutput $OutLog -RedirectStandardError $ErrLog -PassThru
    if ($null -eq $script:WorkerProcess) { throw 'Unable to start agent worker' }
    Write-TrayDiagnostic ('Background Python launcher started PID ' + $script:WorkerProcess.Id)
    Set-TrayStatus 'Запускается'
}
function Stop-AgentWorker {
    $Process = $script:WorkerProcess
    $script:WorkerProcess = $null
    if ($null -eq $Process) { return }
    try {
        if (-not $Process.HasExited) {
            # The Python venv launcher may have a Python child: stop both.
            $PidValue = [int]$Process.Id
            & "$env:SystemRoot\System32\taskkill.exe" /PID $PidValue /T /F 2>$null | Out-Null
            try { $Process.WaitForExit(4000) | Out-Null } catch {}
        }
    } catch {}
    try { $Process.Dispose() } catch {}
}

function Open-HubCommand {
    param([string]$Operation)
    $qPy=$Python.Replace("'","''")
    $qWorker=$Worker.Replace("'","''")
    $extra=if($Operation -eq "add"){" --interactive"}else{""}
    $command="& '$qPy' '$qWorker' hub $Operation$extra"
    $encoded=[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
    Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile','-NoExit','-EncodedCommand',$encoded)
}
$AddHubItem.add_Click({ Open-HubCommand 'add' })
$ListHubItem.add_Click({ Open-HubCommand 'list' })
$AboutItem.add_Click({
    $version = @(& $Python $Worker --version 2>$null)
    $form = New-Object System.Windows.Forms.Form
    $form.Text = 'ASC Remote Hub'
    $form.ClientSize = New-Object System.Drawing.Size(410,140)
    $form.StartPosition = 'CenterScreen'
    $form.FormBorderStyle = 'FixedDialog'
    $form.MaximizeBox = $false
    $form.MinimizeBox = $false
    if($script:TrayIconResource){$form.Icon=$script:TrayIconResource}
    $label = New-Object System.Windows.Forms.Label
    $label.AutoSize=$true
    $label.Location=New-Object System.Drawing.Point(18,22)
    $label.Text=if($LASTEXITCODE -eq 0 -and $version.Count -gt 0){[string]$version[0]}else{'ASC Remote Hub'}
    $link=New-Object System.Windows.Forms.LinkLabel
    $link.AutoSize=$true
    $link.Location=New-Object System.Drawing.Point(18,55)
    $link.Text='github.com/tornado909/asc-remote-hub'
    $link.add_LinkClicked({Start-Process 'https://github.com/tornado909/asc-remote-hub'})
    $close=New-Object System.Windows.Forms.Button
    $close.Text='Закрыть'
    $close.Location=New-Object System.Drawing.Point(300,95)
    $close.Size=New-Object System.Drawing.Size(90,28)
    $close.DialogResult=[System.Windows.Forms.DialogResult]::OK
    $form.AcceptButton=$close
    $form.CancelButton=$close
    $form.Controls.AddRange(@($label,$link,$close))
    try{[void]$form.ShowDialog()}finally{$form.Dispose()}
})
$OpenItem.add_Click({ Start-Process $script:HubUrl })
$RestartItem.add_Click({
    Stop-AgentWorker
    try {
        Start-AgentWorker
    } catch {
        Write-TrayDiagnostic ('Manual restart failed: ' + $_.Exception.GetType().Name + ': ' + $_.Exception.Message)
        Set-TrayStatus 'Ошибка'
    }
})
function Invoke-LocalLifecycle {
    param([ValidateSet('unpair','uninstall')][string]$Action)
    $delete = $Action -eq 'uninstall'
    if (-not $delete -and (Test-Path (Join-Path (Split-Path -Parent $Config) 'hubs'))) {
        $qPy=$Python.Replace("'","''")
        $qWorker=$Worker.Replace("'","''")
        $command="& '$qPy' '$qWorker' hub list; & '$qPy' '$qWorker' hub remove"
        $encoded=[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
        Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile','-NoExit','-EncodedCommand',$encoded)
        return
    }
    $question = if ($delete) {
        'Удалить ASC Remote Hub? Будут отозваны все привязки и удалены файлы агента.'
    } else {
        'Отвязать этот компьютер от текущего хаба? Агент будет остановлен, но приложение останется установленным.'
    }
    $answer=[System.Windows.Forms.MessageBox]::Show($question,'ASC Remote Hub',
        [System.Windows.Forms.MessageBoxButtons]::YesNo,
        [System.Windows.Forms.MessageBoxIcon]::Warning,
        [System.Windows.Forms.MessageBoxDefaultButton]::Button2)
    if($answer -ne [System.Windows.Forms.DialogResult]::Yes){ return }
    $manager=Join-Path $PSScriptRoot 'manage_agent.py'
    $systemPython=(Get-Command python.exe -ErrorAction Stop).Source
    $quotedPy=$systemPython.Replace("'","''")
    $quotedManager=$manager.Replace("'","''")
    $code="& '$quotedPy' '$quotedManager' $Action --yes"
    $encoded=[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($code))
    try{
        Start-Process -FilePath (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe') -ArgumentList @(
            '-NoProfile','-NoExit','-ExecutionPolicy','Bypass','-EncodedCommand',$encoded
        ) -ErrorAction Stop | Out-Null
        $script:Stopping=$true
        Stop-AgentWorker
        $script:Context.ExitThread()
    }catch{
        [System.Windows.Forms.MessageBox]::Show('Не удалось открыть управление агентом: '+$_.Exception.Message)
    }
}
# Changes originate ONLY from a user clicking the local Windows tray.
# The Python helper updates agent.json atomically without touching DPAPI keys.
$script:GameSettings = Join-Path $PSScriptRoot 'game_agent_settings.py'
function Refresh-GameAgentMenu {
    try {
        $json = & $Python $script:GameSettings status
        if ($LASTEXITCODE -ne 0) { throw 'Game Agent local policy reader failed' }
        $result = ([string]($json -join [Environment]::NewLine)) | ConvertFrom-Json
        if ($result.ok -ne $true) { throw 'Invalid Game Agent local policy' }
        $policy = $result.game_agent
        $GameEnabledItem.Checked = $policy.enabled -eq $true
        $GameGpuTestItem.Checked = $policy.gpu_test -eq $true
        $GameCaptureItem.Checked = $policy.capture -eq $true
        $GameGpuTestItem.Enabled = $GameEnabledItem.Checked
        $GameCaptureItem.Enabled = $GameEnabledItem.Checked
        $GameEnabledItem.Enabled = $true
    } catch {
        Write-TrayDiagnostic ('Game Agent settings unavailable: ' + $_.Exception.GetType().Name)
        $GameEnabledItem.Enabled = $false
        $GameGpuTestItem.Enabled = $false
        $GameCaptureItem.Enabled = $false
    }
}
function Set-GameAgentSetting {
    param([ValidateSet('enabled','capture','gpu_test')][string]$Field,
          [bool]$Value)
    if ($Value) {
        $message = switch ($Field) {
            'enabled' { 'Включить экспериментальный ASC Game Agent? Он получит доступ к метаданным доступных окон. Захват изображений останется выключен.' }
            'gpu_test' { 'Разрешить GPU-самотест временного окна, созданного самим Game Agent? RTX будет загружена только по отдельному запросу.' }
            'capture' { 'Разрешить запросы на захват содержимого отдельных окон? Каждый реальный захват дополнительно требует на этом ПК ручного подтверждения в отдельном окне Windows.' }
        }
        $choice = [System.Windows.Forms.MessageBox]::Show(
            $message,'ASC Game Agent',
            [System.Windows.Forms.MessageBoxButtons]::YesNo,
            [System.Windows.Forms.MessageBoxIcon]::Warning,
            [System.Windows.Forms.MessageBoxDefaultButton]::Button2)
        if ($choice -ne [System.Windows.Forms.DialogResult]::Yes) { return }
    }
    $valueText = if ($Value) { 'on' } else { 'off' }
    # Stop the agent before changing the policy. A restarted agent always
    # re-reads local rights; neither stale nor partially written JSON is used.
    Stop-AgentWorker
    try {
        $messages = & $Python $script:GameSettings set $Field $valueText 2>&1
        if ($LASTEXITCODE -ne 0) { throw 'Не удалось изменить локальные разрешения Game Agent' }
        Refresh-GameAgentMenu
        Write-TrayDiagnostic ('Game Agent local setting updated: '+$Field+' '+$valueText)
    } catch {
        Write-TrayDiagnostic ('Game Agent settings failed: '+$_.Exception.GetType().Name)
        [System.Windows.Forms.MessageBox]::Show(
            'Изменение Game Agent не выполнено. Проверьте права доступа и наличие GUI: '+$_.Exception.Message,
            'ASC Game Agent') | Out-Null
    } finally {
        try { Start-AgentWorker } catch {
            Write-TrayDiagnostic ('Cannot restart after Game Agent config: '+$_.Exception.GetType().Name)
        }
        Refresh-GameAgentMenu
    }
}
$GameEnabledItem.add_Click({
    Set-GameAgentSetting -Field 'enabled' -Value (-not $GameEnabledItem.Checked)
})
$GameGpuTestItem.add_Click({
    Set-GameAgentSetting -Field 'gpu_test' -Value (-not $GameGpuTestItem.Checked)
})
$GameCaptureItem.add_Click({
    Set-GameAgentSetting -Field 'capture' -Value (-not $GameCaptureItem.Checked)
})
Refresh-GameAgentMenu

$UnpairItem.add_Click({ Invoke-LocalLifecycle 'unpair' })
$UninstallItem.add_Click({ Invoke-LocalLifecycle 'uninstall' })
$ExitItem.add_Click({
    $script:Stopping = $true
    $script:Tray.Visible = $false
    Stop-AgentWorker
    $script:Context.ExitThread()
})

$Timer = New-Object System.Windows.Forms.Timer
$Timer.Interval = 2000
$Timer.add_Tick({
    if ($script:Stopping) { return }
    $Alive = $false
    try {
        $Alive = $null -ne $script:WorkerProcess -and -not $script:WorkerProcess.HasExited
    } catch {}
    if ($Alive) {
        Refresh-AgentStatus
    } else {
        Set-TrayStatus 'Перезапускается'
        if (([datetime]::UtcNow - $script:LastLaunch).TotalSeconds -ge 30) {
            try { Start-AgentWorker } catch {
                Write-TrayDiagnostic ('Worker restart failed: ' + $_.Exception.GetType().Name + ': ' + $_.Exception.Message)
                Set-TrayStatus 'Ошибка'
            }
        }
    }
})

$script:Context = New-Object System.Windows.Forms.ApplicationContext
try {
    Start-AgentWorker
    $script:Tray.Visible = $true
    $Timer.Start()
    [System.Windows.Forms.Application]::Run($script:Context)
} finally {
    $script:Stopping = $true
    $Timer.Stop()
    Stop-AgentWorker
    $script:Tray.Visible = $false
    $Timer.Dispose()
    $Menu.Dispose()
    $script:Tray.Dispose()
    if ($null -ne $script:TrayIconResource) { $script:TrayIconResource.Dispose() }
    $script:Context.Dispose()
}
