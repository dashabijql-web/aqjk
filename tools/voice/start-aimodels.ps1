# 恢复小模型服务（server.py 起来后会自己切回常驻：向量 + 精排）
Start-ScheduledTask aimodels
foreach ($i in 1..90) {
  Start-Sleep 2
  $h = try { Invoke-RestMethod http://127.0.0.1:8900/health -TimeoutSec 3 } catch { $null }
  if ($h -and $h.'模式' -eq '常驻') { "已恢复：$($h | ConvertTo-Json -Compress)，用了约 $($i * 2) 秒"; break }
}
if (-not ($h -and $h.'模式' -eq '常驻')) { "3 分钟还没回到常驻：$($h | ConvertTo-Json -Compress)" }
nvidia-smi --query-gpu=memory.used,memory.total --format=csv,noheader
