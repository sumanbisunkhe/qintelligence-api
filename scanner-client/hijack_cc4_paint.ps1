# Requires Administrator privileges to modify HKLM registry paths
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Warning "This script requires Administrator privileges. Relaunching as Administrator..."
    Start-Process powershell -Verb RunAs -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    exit
}

Clear-Host
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host " ControlCenter4 'Paint' Target Application Registry Hijack  " -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host ""

# Define target paths
$pythonwPath = "D:\Qpixel\edi\edi\scanner-client\.venv32\Scripts\pythonw.exe"
$scriptPath  = "D:\Qpixel\edi\edi\scanner-client\trigger_button.pyw"
$newCommand  = "`"$pythonwPath`" `"$scriptPath`""

# List of potential Brother ControlCenter TargetApplication registry locations
$registryPaths = @(
    "HKLM:\SOFTWARE\Brother\ControlCenter\4.0\Common\TargetApplication",
    "HKLM:\SOFTWARE\WOW6432Node\Brother\ControlCenter\4.0\Common\TargetApplication",
    "HKCU:\SOFTWARE\Brother\ControlCenter\4.0\Common\TargetApplication"
)

$modifiedCount = 0

foreach ($regPath in $registryPaths) {
    if (Test-Path $regPath) {
        Write-Host "[+] Found Registry Path: $regPath" -ForegroundColor Green
        
        # Check if Paint value exists
        $currentValue = Get-ItemProperty -Path $regPath -Name "Paint" -ErrorAction SilentlyContinue
        
        if ($null -ne $currentValue) {
            Write-Host "    Current 'Paint' Command: $($currentValue.Paint)" -ForegroundColor Yellow
            
            # Create a backup value first
            Set-ItemProperty -Path $regPath -Name "Paint_Backup" -Value $currentValue.Paint -ErrorAction SilentlyContinue
            Write-Host "    Created backup key 'Paint_Backup'" -ForegroundColor Gray
            
            # Update Paint command to point to pythonw.exe + trigger_button.pyw
            Set-ItemProperty -Path $regPath -Name "Paint" -Value $newCommand
            Write-Host "    SUCCESS: Updated 'Paint' to execute custom trigger script." -ForegroundColor Green
            $modifiedCount++
        } else {
            Write-Host "    [-] 'Paint' value not found in this key. Creating it..." -ForegroundColor Yellow
            New-ItemProperty -Path $regPath -Name "Paint" -PropertyType String -Value $newCommand -Force | Out-Null
            Write-Host "    SUCCESS: Created 'Paint' entry." -ForegroundColor Green
            $modifiedCount++
        }
        Write-Host ""
    }
}

if ($modifiedCount -eq 0) {
    Write-Host "[!] Could not locate ControlCenter4 registry entries." -ForegroundColor Red
    Write-Host "    Please ensure ControlCenter4 is installed on this machine." -ForegroundColor Red
} else {
    Write-Host "============================================================" -ForegroundColor Green
    Write-Host " Restarting ControlCenter4 process to apply changes...       " -ForegroundColor Green
    Write-Host "============================================================" -ForegroundColor Green
    
    # Kill running CC4 processes so it reloads the registry on restart
    Get-Process -Name "ControlCenter4", "BrAgent", "cc4" -ErrorAction SilentlyContinue | Stop-Process -Force
    Start-Sleep -Seconds 2
    
    Write-Host ""
    Write-Host "Done! Please open ControlCenter4, leave 'Paint' selected under Target Application, and press OK." -ForegroundColor Cyan
}

Write-Host ""
Read-Host -Prompt "Press Enter to exit"