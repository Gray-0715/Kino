param(
    [Parameter(Mandatory = $true)]
    [string]$DataFile
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationFramework
$raw = [System.IO.File]::ReadAllText($DataFile, [System.Text.Encoding]::UTF8)
$data = ConvertFrom-Json -InputObject $raw
$jl = New-Object System.Windows.Shell.JumpList
foreach ($item in @($data.items)) {
    if ($null -eq $item) { continue }
    $t = New-Object System.Windows.Shell.JumpTask
    $t.CustomCategory = 'Continue Watching'
    $t.Title = [string]$item.title
    $t.Description = [string]$item.description
    $t.ApplicationPath = [string]$data.exePath
    $t.Arguments = '--resume "' + ([string]$item.fingerprint) + '"'
    $t.IconResourcePath = [string]$data.exePath
    $jl.JumpItems.Add($t)
}
$jl.Apply()
