# m2ts エンコーダーのインストーラーを作る(GitHub Actions の Windows で動かします)
#   1) いま動いている Python(tkinter 入りの、ふつうの CPython)を、まるごと build\python に写す(要らないものは除く)
#   2) 写した Python に、ドラッグ&ドロップ用の tkinterdnd2 を入れる
#   3) アイコンを作る
#   4) Inno Setup でまとめる → build\out\m2ts-encoder-setup.exe
$ErrorActionPreference = "Stop"
$env:PYTHONUTF8 = "1"          # Python の表示を UTF-8 に(日本語の表示で止まらないように)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here
$build = Join-Path $here "build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force (Join-Path $build "out") | Out-Null

# ---- 1) Python を写す
$source = & python -c "import sys; print(sys.base_prefix)"
$target = Join-Path $build "python"
Write-Host "Python: $source -> $target"
robocopy $source $target /E /NFL /NDL /NJH /NJS /NP `
    /XD "__pycache__" "test" "tests" "idlelib" "turtledemo" "ensurepip" "Doc" "include" "libs" "Scripts" "Tools" "share" "demos" `
    /XF "*.pdb" "*.pyc" "*.chm" "NEWS.txt" | Out-Null
if ($LASTEXITCODE -ge 8) { throw "Python を写せませんでした(robocopy $LASTEXITCODE)" }
$global:LASTEXITCODE = 0
$python = Join-Path $target "python.exe"
if (-not (Test-Path (Join-Path $target "pythonw.exe"))) { throw "pythonw.exe が、ありません" }

# ---- 2) tkinterdnd2 を入れる(写した Python が、場所を変えても動くことの確かめも兼ねる)
& $python -m pip install --no-warn-script-location --disable-pip-version-check tkinterdnd2
if ($LASTEXITCODE -ne 0) { throw "tkinterdnd2 を入れられませんでした" }
& $python -c "import tkinter, tkinterdnd2, ssl, sqlite3, ctypes; print('tkinter', tkinter.TkVersion)"
if ($LASTEXITCODE -ne 0) { throw "写した Python で、tkinter を読みこめません" }
Get-ChildItem -Path $target -Recurse -Directory -Filter "__pycache__" | Remove-Item -Recurse -Force
if (Test-Path (Join-Path $target "Scripts")) { Remove-Item -Recurse -Force (Join-Path $target "Scripts") }

# ---- 3) アイコン
& python -m pip install --disable-pip-version-check --quiet pillow
& python (Join-Path $here "make_icon.py") (Join-Path $root "m2ts_encoder.pyw") (Join-Path $build "m2ts_encoder.ico")
if ($LASTEXITCODE -ne 0) { throw "アイコンを作れませんでした" }

# ---- 4) Inno Setup
$line = Select-String -Path (Join-Path $root "m2ts_encoder.pyw") -Pattern '^APP_VERSION = "([^"]+)"' | Select-Object -First 1
if (-not $line) { throw "APP_VERSION が、見つかりません" }
$env:APP_VERSION = $line.Matches[0].Groups[1].Value
Write-Host "APP_VERSION: $env:APP_VERSION"
$iscc = (Get-Command iscc -ErrorAction SilentlyContinue).Source
if (-not $iscc) {
    foreach ($candidate in @("${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe")) {
        if (Test-Path $candidate) { $iscc = $candidate; break }
    }
}
if (-not $iscc) {
    choco install innosetup -y --no-progress
    $iscc = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe"
}
Push-Location $here
try {
    & $iscc "m2ts-encoder.iss"
    if ($LASTEXITCODE -ne 0) { throw "Inno Setup が、失敗しました" }
} finally {
    Pop-Location
}
$setup = Join-Path $build "out\m2ts-encoder-setup.exe"
$size = [math]::Round((Get-Item $setup).Length / 1MB, 1)
Write-Host "できました: $setup ($size MB)"
