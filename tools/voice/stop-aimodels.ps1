# 临时停小模型服务，给 Qwen3-TTS 腾显卡（照 说明.md 里"停"的做法）
$h = try { Invoke-RestMethod http://127.0.0.1:8900/health -TimeoutSec 5 } catch { $null }
"停之前：$($h | ConvertTo-Json -Compress)"
Stop-ScheduledTask aimodels
Get-CimInstance Win32_Process | Where-Object { $_.Name -match 'python' -and $_.CommandLine -match 'server\.py' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
wsl --terminate vllm
Start-Sleep 3
nvidia-smi --query-gpu=memory.used,memory.total --format=csv,noheader
