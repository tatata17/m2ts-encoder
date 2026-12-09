# できたインストーラーを、実際に入れて確かめる(GitHub Actions の Windows で動かします)
#   入る / 同梱の Python で tkinter とアプリの自動テストが動く / アプリが起動する /
#   新しい版が入っていれば上書きしない / アンインストールで消える
$ErrorActionPreference = "Stop"
$env:PYTHONUTF8 = "1"          # Python の表示を UTF-8 に(日本語の表示で止まらないように)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here
$setup = Join-Path $here "build\out\m2ts-encoder-setup.exe"
$dir = Join-Path $env:RUNNER_TEMP "m2ts-install"
$name = "m2ts エンコーダー"

function Install($extra) {
    $log = Join-Path $env:RUNNER_TEMP "setup.log"
    $arguments = @("/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/TASKS=desktopicon", "/DIR=`"$dir`"", "/LOG=`"$log`"")
    if ($extra) { $arguments += $extra }
    $process = Start-Process -FilePath $setup -ArgumentList $arguments -Wait -PassThru
    Get-Content $log | Select-String "Python" | ForEach-Object { Write-Host "  $($_.Line)" }
    if ($process.ExitCode -ne 0) { throw "インストーラーが、失敗しました($($process.ExitCode))" }
}
function Check($condition, $what) {
    if (-not $condition) { throw "確かめに失敗: $what" }
    Write-Host "OK: $what"
}

Install
$python = Join-Path $dir "python\python.exe"
$pythonw = Join-Path $dir "python\pythonw.exe"
$app = Join-Path $dir "m2ts_encoder.pyw"
Check (Test-Path $pythonw) "pythonw.exe が入った"
Check (Test-Path $app) "m2ts_encoder.pyw が入った"
Check (Test-Path (Join-Path $dir "m2ts_encoder.ico")) "アイコンが入った"
$startMenu = Join-Path ([Environment]::GetFolderPath("Programs")) "$name.lnk"
$desktop = Join-Path ([Environment]::GetFolderPath("Desktop")) "$name.lnk"
Check (Test-Path -LiteralPath $startMenu) "スタートメニューにショートカットができた"
Check (Test-Path -LiteralPath $desktop) "デスクトップにショートカットができた"
# ショートカットの中身を読む(WScript.Shell は、日本語の名前の .lnk をうまく開けないので、英字の名前に写してから読む)
$copy = Join-Path $env:RUNNER_TEMP "check.lnk"
Copy-Item -LiteralPath $startMenu -Destination $copy -Force
$shell = New-Object -ComObject WScript.Shell
$link = $shell.CreateShortcut($copy)
Write-Host "ショートカット: $($link.TargetPath) $($link.Arguments) / 作業フォルダ $($link.WorkingDirectory) / アイコン $($link.IconLocation)"
Check ((Resolve-Path $link.TargetPath).Path -eq (Resolve-Path $pythonw).Path) "ショートカットが、同梱の pythonw.exe を指している"
Check ($link.Arguments -like "*m2ts_encoder.pyw*") "ショートカットが、アプリ本体を渡している"

& $python -c "import tkinter, tkinterdnd2; root = tkinter.Tk(); root.update(); root.destroy(); print('tkinter ok')"
Check ($LASTEXITCODE -eq 0) "同梱の Python で、tkinter の窓を作れる"
& $python -m pip --version
Check ($LASTEXITCODE -eq 0) "同梱の Python で、pip が動く"
# プラグインが、仮想環境(venv)を作って部品を入れることがある。同梱の Python で、pip つきの venv を作れること
$venv = Join-Path $env:RUNNER_TEMP "venv-check"
if (Test-Path $venv) { Remove-Item -Recurse -Force $venv }
& $python -m venv $venv
Check ($LASTEXITCODE -eq 0 -and (Test-Path (Join-Path $venv "Scripts\python.exe"))) "同梱の Python で、仮想環境(venv)を作れる"
& (Join-Path $venv "Scripts\python.exe") -m pip --version
Check ($LASTEXITCODE -eq 0) "作った仮想環境で、pip が動く"
Remove-Item -Recurse -Force $venv
& $python (Join-Path $root "tests\run_tests.py")
Check ($LASTEXITCODE -eq 0) "同梱の Python で、アプリの自動テストが通る"

# アプリを起動して、しばらく落ちないこと
$process = Start-Process -FilePath $pythonw -ArgumentList "`"$app`"" -WorkingDirectory $dir -PassThru
Start-Sleep -Seconds 12
Check (-not $process.HasExited) "アプリが起動して、12秒たっても動いている"
Stop-Process -Id $process.Id -Force
Start-Sleep -Seconds 2

# アプリの中で新しい版に更新したあとで、古いインストーラーを使っても、古い版に戻らないこと
$text = [IO.File]::ReadAllText($app, [Text.UTF8Encoding]::new($false))
$text = [regex]::Replace($text, '(?m)^APP_VERSION = "[^"]+"', 'APP_VERSION = "2099.01.01.1"')
[IO.File]::WriteAllText($app, $text, [Text.UTF8Encoding]::new($false))
Install
Check ((Select-String -Path $app -Pattern '^APP_VERSION = "2099\.01\.01\.1"' -Quiet)) "新しい版が入っていれば、上書きしない"
# 逆に、古い版が入っていれば、上書きすること
$text = [regex]::Replace($text, '(?m)^APP_VERSION = "[^"]+"', 'APP_VERSION = "2020.01.01.1"')
[IO.File]::WriteAllText($app, $text, [Text.UTF8Encoding]::new($false))
Install
Check (-not (Select-String -Path $app -Pattern '^APP_VERSION = "2020\.01\.01\.1"' -Quiet)) "古い版が入っていれば、上書きする"

# 「この PC の Python を使う」で入れなおす: 同梱の Python は入らず、ショートカットが、その Python を指すこと
$own = (& python -c "import sys; print(sys.base_prefix)").Trim()
Install "/PYTHONEXE=`"$own\python.exe`""
Check (-not (Test-Path (Join-Path $dir "python"))) "この PC の Python を使うときは、同梱の Python を入れない(前のものも片づける)"
Copy-Item -LiteralPath $startMenu -Destination $copy -Force
$link = $shell.CreateShortcut($copy)
Write-Host "ショートカット: $($link.TargetPath) $($link.Arguments)"
Check ((Resolve-Path $link.TargetPath).Path -eq (Resolve-Path (Join-Path $own "pythonw.exe")).Path) "ショートカットが、この PC の pythonw.exe を指している"
& (Join-Path $own "python.exe") -c "import tkinterdnd2; print('tkinterdnd2 ok')"
Check ($LASTEXITCODE -eq 0) "この PC の Python に、ドラッグ&ドロップの部品が入った"
$process = Start-Process -FilePath (Join-Path $own "pythonw.exe") -ArgumentList "`"$app`"" -WorkingDirectory $dir -PassThru
Start-Sleep -Seconds 12
Check (-not $process.HasExited) "この PC の Python で、アプリが起動して、12秒たっても動いている"
Stop-Process -Id $process.Id -Force
Start-Sleep -Seconds 2
# 何も指定しないで入れなおすと、前の選択(この PC の Python)のまま
Install
Check (-not (Test-Path (Join-Path $dir "python"))) "入れなおしても、前に選んだ Python のまま"
# 同梱に戻せる
Install "/PYTHONEXE=bundled"
Check (Test-Path $pythonw) "同梱の Python に戻せる"
Copy-Item -LiteralPath $startMenu -Destination $copy -Force
$link = $shell.CreateShortcut($copy)
Check ((Resolve-Path $link.TargetPath).Path -eq (Resolve-Path $pythonw).Path) "同梱に戻すと、ショートカットも同梱の pythonw.exe を指す"

# アンインストール(「ログ」フォルダは残す)
New-Item -ItemType Directory -Force (Join-Path $dir "ログ") | Out-Null
Set-Content -Path (Join-Path $dir "ログ\test.txt") -Value "log"
foreach ($tool in @("ffmpeg.exe", "ffprobe.exe", "rplsinfo.exe")) { Set-Content -Path (Join-Path $dir $tool) -Value "user file" }
$uninstaller = Join-Path $dir "unins000.exe"
Check (Test-Path $uninstaller) "アンインストーラーがある"
Start-Process -FilePath $uninstaller -ArgumentList "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART" -Wait
Start-Sleep -Seconds 5
Check (-not (Test-Path (Join-Path $dir "python"))) "アンインストールで、Python が消えた"
Check (-not (Test-Path $app)) "アンインストールで、アプリ本体が消えた"
Check (-not (Test-Path -LiteralPath $startMenu)) "アンインストールで、スタートメニューのショートカットが消えた"
Check (-not (Test-Path -LiteralPath $desktop)) "アンインストールで、デスクトップのショートカットが消えた"
Check (Test-Path (Join-Path $dir "ログ\test.txt")) "アンインストールしても、「ログ」フォルダは残る"
foreach ($tool in @("ffmpeg.exe", "ffprobe.exe", "rplsinfo.exe")) {
    Check (Test-Path (Join-Path $dir $tool)) "黙ってアンインストールしたときは、$tool を残す(利用者が置いたものかもしれないため)"
}
Write-Host "すべて確かめました"
