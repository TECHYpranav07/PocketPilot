param([Parameter(ValueFromPipeline=$true)][string]$Line)
begin {
    $samples = @{}
}
process {
    foreach ($match in [regex]::Matches($Line,'\b(voice_decision_ms|planning_ms|agent_ms|capture_ms|ocr_ms|backend_ms)=(\d+)\b')) {
        $key = $match.Groups[1].Value
        if ($Line -match '\bsource=([\w-]+)' ) { $key += " / " + $Matches[1] }
        if (!$samples.ContainsKey($key)) { $samples[$key] = [System.Collections.Generic.List[long]]::new() }
        $samples[$key].Add([long]$match.Groups[2].Value)
    }
}
end {
    foreach ($key in ($samples.Keys | Sort-Object)) {
        $values = $samples[$key]
        $values.Sort()
        $p95 = $values[[int][Math]::Ceiling(0.95*$values.Count)-1]
        [pscustomobject]@{
            Metric = $key
            Count = $values.Count
            P50ms = $values[[int][Math]::Ceiling(0.5*$values.Count)-1]
            P95ms = $p95
            SmallSample = $values.Count -lt 20
        }
    }
}
