$ErrorActionPreference = "Stop"

$AssetsDir = "app\src\main\assets\viewer\vendor"
$KatexDir = Join-Path $AssetsDir "katex"
New-Item -ItemType Directory -Force -Path $KatexDir | Out-Null

Write-Host "Downloading markdown-it 14.1.0..."
Invoke-WebRequest -Uri "https://cdn.jsdelivr.net/npm/markdown-it@14.1.0/dist/markdown-it.min.js" `
    -OutFile (Join-Path $AssetsDir "markdown-it.min.js")

Write-Host "Downloading KaTeX 0.16.11..."
$TmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("katex_" + [System.Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $TmpDir | Out-Null

try {
    $TarFile = Join-Path $TmpDir "katex.tar.gz"
    Invoke-WebRequest -Uri "https://github.com/KaTeX/KaTeX/releases/download/v0.16.11/katex.tar.gz" -OutFile $TarFile
    tar -xzf $TarFile -C $TmpDir

    Copy-Item (Join-Path $TmpDir "katex\katex.min.js") $KatexDir -Force
    Copy-Item (Join-Path $TmpDir "katex\katex.min.css") $KatexDir -Force
    Copy-Item (Join-Path $TmpDir "katex\contrib\auto-render.min.js") $KatexDir -Force
    $FontsDst = Join-Path $KatexDir "fonts"
    if (Test-Path $FontsDst) { Remove-Item $FontsDst -Recurse -Force }
    Copy-Item (Join-Path $TmpDir "katex\fonts") $FontsDst -Recurse -Force
    Write-Host "Offline viewer vendor assets ready in $AssetsDir"
} finally {
    if (Test-Path $TmpDir) { Remove-Item $TmpDir -Recurse -Force }
}
