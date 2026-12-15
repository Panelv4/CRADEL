Add-Type -AssemblyName System.Speech | Out-Null
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
$OutputEncoding = [Console]::OutputEncoding

$eng = New-Object System.Speech.Recognition.SpeechRecognitionEngine
try {
  $eng.SetInputToDefaultAudioDevice()
  $eng.BabbleTimeout = New-TimeSpan -Seconds 2
  $eng.EndSilenceTimeout = New-TimeSpan -Milliseconds 700
  $eng.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
  $handler = [System.EventHandler[System.Speech.Recognition.SpeechRecognizedEventArgs]] {
    param($sender, $e)
    if ($e.Result -and $e.Result.Text) {
      [Console]::Out.WriteLine($e.Result.Text)
      [Console]::Out.Flush()
    }
  }
  $eng.add_SpeechRecognized($handler)
  $eng.RecognizeAsync([System.Speech.Recognition.RecognizeMode]::Multiple)
  while ($true) {
    $line = [Console]::In.ReadLine()
    if ($null -eq $line -or $line -eq 'QUIT') { break }
  }
} catch {
  [Console]::Error.WriteLine($_.Exception.Message)
} finally {
  try { $eng.RecognizeAsyncStop() } catch {}
  try { $eng.Dispose() } catch {}
}
