param([Parameter(ValueFromPipeline=$true)][string]$Line)
begin {
    $samples = @{}
    $tasksTotal = 0
    $tasksSucceeded = 0
    $approvalDiagnostics = @{}
}
process {
    if ($Line -match '\btotal_task_ms=(\d+)\b') {
        $tasksTotal++
        if ($Line -match '\bsucceeded=true\b') { $tasksSucceeded++ }
    }
    if ($Line -match '\bapproval_check=([\w-]+)') {
        $code = $Matches[1]
        if (!$approvalDiagnostics.ContainsKey($code)) { $approvalDiagnostics[$code] = 0 }
        $approvalDiagnostics[$code]++
    }
    $pattern = '\b(speech_recognition_ms|screen_capture_ms|accessibility_ms|ocr_ms|image_encoding_ms|network_ms|model_inference_ms|action_execution_ms|verification_ms|total_task_ms|voice_decision_ms|planning_ms|agent_ms|capture_ms|backend_ms)=(\d+)\b'
    foreach ($match in [regex]::Matches($Line, $pattern)) {
        $key = $match.Groups[1].Value
        if ($Line -match '\bsource=([\w-]+)') { $key += " / " + $Matches[1] }
        if (!$samples.ContainsKey($key)) { $samples[$key] = [System.Collections.Generic.List[long]]::new() }
        $samples[$key].Add([long]$match.Groups[2].Value)
    }
}
end {
    foreach ($key in ($samples.Keys | Sort-Object)) {
        $values = $samples[$key]
        $values.Sort()
        $p50 = $values[[int][Math]::Ceiling(0.5 * $values.Count) - 1]
        $p95 = $values[[int][Math]::Ceiling(0.95 * $values.Count) - 1]
        [pscustomobject]@{
            Metric      = $key
            Count       = $values.Count
            P50ms       = $p50
            P95ms       = $p95
            Minms       = $values[0]
            Maxms       = $values[$values.Count - 1]
            SmallSample = $values.Count -lt 20
        }
    }
    if ($tasksTotal -gt 0) {
        $successRate = [Math]::Round(($tasksSucceeded / $tasksTotal) * 100, 1)
        $failureRate = [Math]::Round((($tasksTotal - $tasksSucceeded) / $tasksTotal) * 100, 1)
        Write-Host "`nTask summary: $tasksSucceeded / $tasksTotal succeeded ($successRate% success, $failureRate% failure)"
    }
    if ($approvalDiagnostics.Count -gt 0) {
        Write-Host "Approval checks:" ($approvalDiagnostics.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } -join ", ")
    }
}
