$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$PSStyle.OutputRendering = 'PlainText'
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)

try {
    $source = [Console]::In.ReadToEnd()
    $script = [scriptblock]::Create($source)
    & $script
    $completed = $?
    if ($null -ne $LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    if (-not $completed) {
        exit 1
    }
    exit 0
} catch {
    [Console]::Error.WriteLine($_.ToString())
    exit 1
}
