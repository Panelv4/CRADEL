Add-Type -AssemblyName UIAutomationClient | Out-Null
Add-Type -AssemblyName System.Windows.Forms | Out-Null
Add-Type -MemberDefinition @"
[DllImport("user32.dll")] public static extern bool SetCursorPos(int X, int Y);
[DllImport("user32.dll")] public static extern void mouse_event(int f, int dx, int dy, int d, int e);
"@ -Name U -Namespace Craedel

$script:cache = New-Object System.Collections.Generic.List[Object]
$MAX = 120
$WMAX = 12
$WALK = 800

function J([string]$s) {
  if ($null -eq $s) { return '""' }
  $t = [string]$s
  $t = $t.Replace('\','\\').Replace('"','\"').Replace("`r",' ').Replace("`n",' ').Replace("`t",' ')
  return '"' + $t + '"'
}
function B($v) { if ($v) { 'true' } else { 'false' } }
function Has($el, $pat) {
  $p = $null
  try { return [bool]$el.TryGetCurrentPattern($pat, [ref]$p) } catch { return $false }
}
function Role($ct) {
  $n = [string]$ct.ProgrammaticName
  if ($n.StartsWith('ControlType.')) { $n = $n.Substring(12) }
  switch ($n) {
    'Edit' { return 'EditText' }
    'Hyperlink' { return 'Button' }
    'ComboBox' { return 'Spinner' }
    'Text' { return 'TextView' }
    'Slider' { return 'SeekBar' }
    'Document' { return 'EditText' }
    'SplitButton' { return 'Button' }
    'Image' { return 'ImageView' }
    default { return $n }
  }
}
function SkipWin([string]$n) {
  if ([string]::IsNullOrEmpty($n)) { return $false }
  return $n.IndexOf('CRADEL') -ge 0
}
function Interesting($el, $c, $role) {
  if ($c.IsOffscreen) { return $false }
  $r = $c.BoundingRectangle
  if ($r.Width -le 1 -or $r.Height -le 1) { return $false }
  if (Has $el ([System.Windows.Automation.InvokePattern]::Pattern)) { return $true }
  if (Has $el ([System.Windows.Automation.ValuePattern]::Pattern)) { return $true }
  if (Has $el ([System.Windows.Automation.TogglePattern]::Pattern)) { return $true }
  if (Has $el ([System.Windows.Automation.SelectionItemPattern]::Pattern)) { return $true }
  if (Has $el ([System.Windows.Automation.ScrollPattern]::Pattern)) { return $true }
  switch ($role) {
    'Button' { return $true }
    'EditText' { return $true }
    'CheckBox' { return $true }
    'RadioButton' { return $true }
    'Spinner' { return $true }
    'MenuItem' { return $true }
    'TabItem' { return $true }
    'Tab' { return $true }
    'TreeItem' { return $true }
    'DataItem' { return $true }
    'ListItem' { return $true }
    'SeekBar' { return $true }
    'Window' { return $true }
    'TextView' { return -not [string]::IsNullOrEmpty($c.Name) }
    'ImageView' { return -not [string]::IsNullOrEmpty($c.Name) }
    default { return -not [string]::IsNullOrEmpty($c.Name) }
  }
}
function AddNode($el) {
  if ($script:cache.Count -ge $MAX) { return }
  try {
    $c = $el.Current
    $role = Role $c.ControlType
    if (-not (Interesting $el $c $role)) { return }
    $r = $c.BoundingRectangle
    $id = 'n' + $script:cache.Count
    $script:cache.Add($el) | Out-Null
    $inv = Has $el ([System.Windows.Automation.InvokePattern]::Pattern)
    $edit = Has $el ([System.Windows.Automation.ValuePattern]::Pattern)
    if (-not $edit) { $edit = ($role -eq 'EditText') }
    $scr = Has $el ([System.Windows.Automation.ScrollPattern]::Pattern)
    $auto = [string]$c.AutomationId
    if ($auto.Length -gt 40) { $auto = $auto.Substring(0,40) }
    $name = [string]$c.Name
    if ($name.Length -gt 80) { $name = $name.Substring(0,80) }
    $script:parts.Add(('{"id":' + (J $id) + ',"role":' + (J $role) + ',"name":' + (J $name) + ',"autoId":' + (J $auto) + ',"x":' + [int]$r.X + ',"y":' + [int]$r.Y + ',"w":' + [int]$r.Width + ',"h":' + [int]$r.Height + ',"invoke":' + (B $inv) + ',"edit":' + (B $edit) + ',"scroll":' + (B $scr) + ',"password":' + (B $c.IsPassword) + ',"enabled":' + (B $c.IsEnabled) + '}'))
  } catch {}
}
function Walk($root) {
  $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
  $stack = New-Object System.Collections.Generic.Stack[Object]
  $stack.Push($root)
  $n = 0
  while ($stack.Count -gt 0 -and $script:cache.Count -lt $MAX) {
    $cur = $stack.Pop()
    $n++
    if ($n -gt $WALK) { break }
    AddNode $cur
    try {
      $ch = $walker.GetFirstChild($cur)
      $acc = New-Object System.Collections.Generic.List[Object]
      while ($null -ne $ch) {
        $acc.Add($ch) | Out-Null
        $ch = $walker.GetNextSibling($ch)
      }
      for ($i = $acc.Count - 1; $i -ge 0; $i--) { $stack.Push($acc[$i]) }
    } catch {}
  }
}
function ForegroundWindow() {
  $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
  $el = [System.Windows.Automation.AutomationElement]::FocusedElement
  if ($null -eq $el) { return [System.Windows.Automation.AutomationElement]::RootElement }
  for ($i = 0; $i -lt 24; $i++) {
    try {
      if ($el.Current.ControlType -eq [System.Windows.Automation.ControlType]::Window) { break }
      $p = $walker.GetParent($el)
      if ($null -eq $p) { break }
      $el = $p
    } catch { break }
  }
  return $el
}
function DoObserve() {
  $script:cache.Clear()
  $script:parts = New-Object System.Collections.Generic.List[String]
  $root = [System.Windows.Automation.AutomationElement]::RootElement
  $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::Window)
  $wins = $root.FindAll([System.Windows.Automation.TreeScope]::Children, $cond)
  $picked = New-Object System.Collections.Generic.List[Object]
  $wc = 0
  for ($i = 0; $i -lt $wins.Count -and $wc -lt $WMAX; $i++) {
    $w = $wins.Item($i)
    try {
      $nm = [string]$w.Current.Name
      if (SkipWin $nm) { continue }
      AddNode $w
      $picked.Add($w) | Out-Null
      $wc++
    } catch {}
  }
  $fg = ForegroundWindow
  $title = ''
  $proc = ''
  try {
    $fn = [string]$fg.Current.Name
    if (SkipWin $fn) {
      if ($picked.Count -gt 0) { $fg = $picked[0] }
    }
    $title = [string]$fg.Current.Name
    $pid = $fg.Current.ProcessId
    $pr = Get-Process -Id $pid -ErrorAction SilentlyContinue
    if ($pr) { $proc = [string]$pr.ProcessName }
    $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
    $ch = $walker.GetFirstChild($fg)
    while ($null -ne $ch -and $script:cache.Count -lt $MAX) {
      Walk $ch
      $ch = $walker.GetNextSibling($ch)
    }
  } catch {}
  $nodes = '[' + [string]::Join(',', $script:parts.ToArray()) + ']'
  return '{"ok":true,"process":' + (J $proc) + ',"title":' + (J $title) + ',"nodes":' + $nodes + '}'
}
function Idx($id) {
  if ($null -eq $id) { return -1 }
  $s = [string]$id
  if ($s.StartsWith('n')) { $s = $s.Substring(1) }
  $n = 0
  if ([int]::TryParse($s, [ref]$n)) { return $n }
  return -1
}
function El($id) {
  $i = Idx $id
  if ($i -lt 0 -or $i -ge $script:cache.Count) { return $null }
  return $script:cache[$i]
}
function ClickXY($x, $y) {
  [Craedel.U]::SetCursorPos([int]$x, [int]$y) | Out-Null
  [Craedel.U]::mouse_event(2, 0, 0, 0, 0)
  [Craedel.U]::mouse_event(4, 0, 0, 0, 0)
}
function DoInvoke($id) {
  $el = El $id
  if ($null -eq $el) { return '{"ok":false,"message":"no such node"}' }
  $p = $null
  if ($el.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$p)) {
    $p.Invoke()
    return '{"ok":true,"message":"invoked"}'
  }
  try {
    $pt = $el.GetClickablePoint()
    ClickXY $pt.X $pt.Y
    return '{"ok":true,"message":"clicked"}'
  } catch {
    $r = $el.Current.BoundingRectangle
    ClickXY ($r.X + $r.Width/2) ($r.Y + $r.Height/2)
    return '{"ok":true,"message":"clicked"}'
  }
}
function DoType($id, $text) {
  $el = El $id
  if ($null -ne $el) {
    try { $el.SetFocus() } catch {}
    $p = $null
    if ($el.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern, [ref]$p)) {
      $p.SetValue([string]$text)
      return '{"ok":true,"message":"set"}'
    }
  }
  $esc = [regex]::Replace([string]$text, '([+\^%~(){}])', '{$1}')
  [System.Windows.Forms.SendKeys]::SendWait($esc)
  return '{"ok":true,"message":"typed"}'
}
function DoScroll($id, $dir, $amt) {
  $el = El $id
  $delta = 120 * [int]$amt
  if ($dir -eq 'up' -or $dir -eq 'left') { $delta = -$delta }
  $x = 400; $y = 300
  if ($null -ne $el) {
    $r = $el.Current.BoundingRectangle
    $x = [int]($r.X + $r.Width/2)
    $y = [int]($r.Y + $r.Height/2)
    $p = $null
    if ($el.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern, [ref]$p)) {
      $inc = [System.Windows.Automation.ScrollAmount]::SmallIncrement
      $dec = [System.Windows.Automation.ScrollAmount]::SmallDecrement
      $none = [System.Windows.Automation.ScrollAmount]::NoAmount
      $vert = $inc
      if ($dir -eq 'up' -or $dir -eq 'left') { $vert = $dec }
      try {
        if ($dir -eq 'left' -or $dir -eq 'right') { $p.Scroll($vert, $none) }
        else { $p.Scroll($none, $vert) }
        return '{"ok":true,"message":"scrolled"}'
      } catch {}
    }
  }
  ClickXY $x $y
  if ($dir -eq 'left' -or $dir -eq 'right') {
    [Craedel.U]::mouse_event(0x1000, 0, 0, $delta, 0)
  } else {
    [Craedel.U]::mouse_event(0x0800, 0, 0, $delta, 0)
  }
  return '{"ok":true,"message":"scrolled"}'
}
function DoPress($key) {
  switch ($key) {
    'enter' { [System.Windows.Forms.SendKeys]::SendWait('{ENTER}') }
    'back' { [System.Windows.Forms.SendKeys]::SendWait('{ESC}') }
    'tab' { [System.Windows.Forms.SendKeys]::SendWait('{TAB}') }
    'esc' { [System.Windows.Forms.SendKeys]::SendWait('{ESC}') }
    default { return '{"ok":false,"message":"unsupported key"}' }
  }
  return '{"ok":true,"message":"pressed"}'
}
function DoOpen($name) {
  $value = ([string]$name).Trim()
  # URLs have already passed the Kotlin-side http(s) check and policy gate.
  if ($value -match '^https?://') {
    Start-Process $value | Out-Null
    return '{"ok":true,"message":"navigation requested"}'
  }
  # Resolve installed Windows apps by their exact Start menu display name. Never
  # execute model-provided strings as commands, paths or shell expressions.
  $apps = @(Get-StartApps | Where-Object { $_.Name -ieq $value })
  if ($apps.Count -eq 0) {
    return '{"ok":false,"message":"No exact Windows Start menu app match. Use a visible app name or ask the user."}'
  }
  if ($apps.Count -ne 1) {
    return '{"ok":false,"message":"Multiple Windows Start menu apps have that name. Ask the user to disambiguate."}'
  }
  Start-Process explorer.exe -ArgumentList @("shell:AppsFolder\$($apps[0].AppID)") | Out-Null
  return '{"ok":true,"message":"launch requested"}'
}
function DoClick($x, $y) {
  ClickXY $x $y
  return '{"ok":true,"message":"clicked"}'
}

[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
$OutputEncoding = [Console]::OutputEncoding
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  if ($line -eq 'QUIT') { break }
  try {
    $cmd = $line | ConvertFrom-Json
    $op = [string]$cmd.op
    $out = '{"ok":false,"message":"unknown op"}'
    switch ($op) {
      'observe' { $out = DoObserve }
      'invoke' { $out = DoInvoke $cmd.id }
      'click' { $out = DoClick $cmd.x $cmd.y }
      'type' { $out = DoType $cmd.id $cmd.text }
      'scroll' { $out = DoScroll $cmd.id $cmd.direction $cmd.amount }
      'press' { $out = DoPress $cmd.key }
      'open' { $out = DoOpen $cmd.name }
      'ping' { $out = '{"ok":true,"message":"pong"}' }
    }
    [Console]::Out.WriteLine($out)
  } catch {
    $m = [string]$_.Exception.Message
    if ($m.Length -gt 200) { $m = $m.Substring(0,200) }
    [Console]::Out.WriteLine('{"ok":false,"message":' + (J $m) + '}')
  }
  [Console]::Out.Flush()
}
