; m2ts エンコーダーのインストーラー(Inno Setup)
; ビルドは installer\build.ps1 から(GitHub Actions の .github/workflows/installer.yml が呼びます)。
; 入れる先は、ユーザーごとのフォルダ(管理者の権限は要りません)。アプリが自分で更新できるように、書きこめる場所に置きます。

#define AppName "m2ts エンコーダー"
#define AppVersion GetEnv("APP_VERSION")
#if AppVersion == ""
  #error APP_VERSION が、環境変数に入っていません(build.ps1 から呼んでください)
#endif

[Setup]
AppId={{6F0B6C2E-3B1D-4D0C-9A35-7C2A4E0D5B11}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher=tatata17
AppPublisherURL=https://tatata17.github.io/m2ts-encoder/
AppSupportURL=https://tatata17.github.io/m2ts-encoder/
DefaultDirName={localappdata}\Programs\m2ts-encoder
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=build\out
OutputBaseFilename=m2ts-encoder-setup
SetupIconFile=build\m2ts_encoder.ico
UninstallDisplayIcon={app}\m2ts_encoder.ico
UninstallDisplayName={#AppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "japanese"; MessagesFile: "compiler:Languages\Japanese.isl"

[Tasks]
Name: "desktopicon"; Description: "デスクトップにアイコンを作る"; GroupDescription: "追加のアイコン:"

[InstallDelete]
; 前に入れた Python を、先に片づける(同梱の Python の版を上げたとき、古い版のファイルと混ざらないように。この PC の Python を使うことにしたときは、ここで消えたままになる)
Type: filesandordirs; Name: "{app}\python"
Type: filesandordirs; Name: "{app}\__pycache__"

[Files]
; アプリを動かす Python(tkinter・pip・tkinterdnd2 入り)。PC に Python が入っていなくても動きます
; (この PC にすでにある Python を使う、を選んだときは、入れません)
Source: "build\python\*"; DestDir: "{app}\python"; Flags: recursesubdirs createallsubdirs ignoreversion; Check: UseBundledPython
; アプリ本体。すでに、もっと新しい版が入っているとき(アプリの中で更新したあと)は、上書きしません
Source: "..\m2ts_encoder.pyw"; DestDir: "{app}"; Flags: ignoreversion; Check: ShouldInstallApp
Source: "build\m2ts_encoder.ico"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\{#AppName}"; Filename: "{code:PythonwPath}"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; IconFilename: "{app}\m2ts_encoder.ico"
Name: "{userdesktop}\{#AppName}"; Filename: "{code:PythonwPath}"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; IconFilename: "{app}\m2ts_encoder.ico"; Tasks: desktopicon

[Run]
; この PC の Python を使うときは、ドラッグ&ドロップのための部品(tkinterdnd2)を、その Python に足す(足せなくても、アプリは動きます)
Filename: "{code:PythonExePath}"; Parameters: "-m pip install --disable-pip-version-check --no-warn-script-location tkinterdnd2"; StatusMsg: "ドラッグ&ドロップの部品を入れています..."; Flags: runhidden; Check: UseExistingPython
Filename: "{code:PythonwPath}"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; Description: "{#AppName} を起動する"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
; アプリを動かしている間にできたもの。設定(%LOCALAPPDATA%\m2ts_encoder)と「ログ」フォルダは、残します
Type: filesandordirs; Name: "{app}\python"
Type: filesandordirs; Name: "{app}\__pycache__"
Type: files; Name: "{app}\m2ts_encoder.pyw"
Type: files; Name: "{app}\m2ts_encoder.pyw.bak"
Type: files; Name: "{app}\TsSplitter.exe"
Type: files; Name: "{app}\ffmpeg.exe"
Type: files; Name: "{app}\ffprobe.exe"
Type: dirifempty; Name: "{app}"

[Code]
// 入っている m2ts_encoder.pyw から、版番号(APP_VERSION = "…")を読む。読めなければ、空
function ReadAppVersion(const FileName: String): String;
var
  Lines: TArrayOfString;
  I, P: Integer;
  S: String;
begin
  Result := '';
  if not LoadStringsFromFile(FileName, Lines) then
    Exit;
  for I := 0 to GetArrayLength(Lines) - 1 do
  begin
    S := Lines[I];
    if Pos('APP_VERSION = "', S) = 1 then
    begin
      Delete(S, 1, Length('APP_VERSION = "'));
      P := Pos('"', S);
      if P > 0 then
        Result := Copy(S, 1, P - 1);
      Exit;
    end;
  end;
end;

// 「2026.12.05.2」の先頭の数字を取り出して、S からは取りのぞく
function TakePart(var S: String): Integer;
var
  P: Integer;
begin
  P := Pos('.', S);
  if P = 0 then
  begin
    Result := StrToIntDef(S, 0);
    S := '';
  end
  else
  begin
    Result := StrToIntDef(Copy(S, 1, P - 1), 0);
    Delete(S, 1, P);
  end;
end;

// A が B より新しい版か
function IsNewer(A, B: String): Boolean;
var
  X, Y: Integer;
begin
  Result := False;
  while (A <> '') or (B <> '') do
  begin
    X := TakePart(A);
    Y := TakePart(B);
    if X <> Y then
    begin
      Result := X > Y;
      Exit;
    end;
  end;
end;

// ---- どの Python で動かすか -------------------------------------------------
// ふつうは、同梱の Python を {app}\python に入れる。この PC に、条件に合う Python がすでにあるときだけ、
// 「それを使う」を選べるページを出す(はじめの選択は、同梱のほう)。
//   条件: 正式版の 3.13 以降(64bit) / tkinter が入っている / pythonw.exe がある / Microsoft Store 版ではない
//   (Store 版は、設定やプラグインの置き場所が別の場所に付けかえられるので、対象にしない)
// コマンドラインの /PYTHONEXE="…\python.exe" で、使う Python を名指しできる。/PYTHONEXE=bundled で、同梱を使う。
var
  FoundDirs, FoundVersions: TArrayOfString;      // 使える Python(見つけた順。多くて 4 つ)
  PythonPage: TInputOptionWizardPage;

function CheckPython(const Dir: String; var Version: String): Boolean;
var
  Code: Integer;
  OutFile: String;
  Lines: TArrayOfString;
begin
  Result := False;
  Version := '';
  if (Dir = '') or (Pos('windowsapps', Lowercase(Dir)) > 0) then
    Exit;
  if not (FileExists(AddBackslash(Dir) + 'python.exe') and FileExists(AddBackslash(Dir) + 'pythonw.exe')) then
    Exit;
  OutFile := ExpandConstant('{tmp}\pyver.txt');
  DeleteFile(OutFile);
  // 正式版(final)の 3.13 以降・64bit・tkinter 入り、だけを通す
  if not Exec(AddBackslash(Dir) + 'python.exe',
      '-c "import sys, tkinter; open(sys.argv[1], ''w'').write(''%d.%d.%d'' % sys.version_info[:3]); sys.exit(0 if sys.version_info >= (3, 13) and sys.version_info.releaselevel == ''final'' and sys.maxsize > 2**32 else 3)" "' + OutFile + '"',
      '', SW_HIDE, ewWaitUntilTerminated, Code) then
    Exit;
  if LoadStringsFromFile(OutFile, Lines) and (GetArrayLength(Lines) > 0) then
    Version := Lines[0];
  Log('Python の候補: ' + Dir + ' / 版 ' + Version + ' / 結果 ' + IntToStr(Code));
  Result := (Code = 0);
end;

// 候補に足す(同じフォルダは、足さない)。足した場所(すでにあれば、その場所)を返す。入らなければ -1
function AddFound(const Dir, Version: String): Integer;
var
  I, N: Integer;
begin
  N := GetArrayLength(FoundDirs);
  for I := 0 to N - 1 do
    if CompareText(FoundDirs[I], Dir) = 0 then
    begin
      Result := I;
      Exit;
    end;
  if N >= 4 then
  begin
    Result := -1;
    Exit;
  end;
  SetArrayLength(FoundDirs, N + 1);
  SetArrayLength(FoundVersions, N + 1);
  FoundDirs[N] := Dir;
  FoundVersions[N] := Version;
  Result := N;
end;

procedure LookInRegistry(Root: Integer);
var
  Names: TArrayOfString;
  I: Integer;
  Dir, Version: String;
begin
  if not RegGetSubkeyNames(Root, 'Software\Python\PythonCore', Names) then
    Exit;
  for I := GetArrayLength(Names) - 1 downto 0 do      // 新しい版から
  begin
    if RegQueryStringValue(Root, 'Software\Python\PythonCore\' + Names[I] + '\InstallPath', '', Dir) then
    begin
      Dir := RemoveBackslashUnlessRoot(Dir);
      if CheckPython(Dir, Version) then
        AddFound(Dir, Version);
    end;
  end;
end;

procedure InitializeWizard;
var
  Forced, Previous, Version: String;
  I, Prefer: Integer;
begin
  Prefer := -1;
  Forced := ExpandConstant('{param:PYTHONEXE|}');
  if Lowercase(Forced) = 'bundled' then
  begin
    Log('Python: 同梱を使う(コマンドラインの指定)');
    Exit;
  end;
  if Forced <> '' then
  begin
    if CheckPython(RemoveBackslashUnlessRoot(ExtractFileDir(Forced)), Version) then
      Prefer := AddFound(RemoveBackslashUnlessRoot(ExtractFileDir(Forced)), Version)
    else
      Log('Python: 指定された Python は使えないので、同梱を使う: ' + Forced);
  end
  else
  begin
    // 前に入れたとき「この PC の Python を使う」を選んでいて、その Python がまだ使えるなら、同じ選択から始める
    Previous := GetPreviousData('ExistingPython', '');
    if (Previous <> '') and CheckPython(Previous, Version) then
      Prefer := AddFound(Previous, Version);
    LookInRegistry(HKEY_CURRENT_USER);
    LookInRegistry(HKEY_LOCAL_MACHINE);
  end;
  if GetArrayLength(FoundDirs) = 0 then
  begin
    Log('Python: 使える Python が見つからないので、同梱を使う');
    Exit;
  end;
  PythonPage := CreateInputOptionPage(wpSelectDir,
    'アプリを動かす Python', 'この PC に、使える Python が見つかりました。',
    'どの Python で、アプリを動かしますか?' + #13#10 +
    '迷ったら、いちばん上のままにしてください(この PC の Python を消したり入れかえたりしても、アプリが動かなくならないため)。',
    True, False);
  PythonPage.Add('アプリ専用の Python を入れる(おすすめ。約 120 MB 使います)');
  for I := 0 to GetArrayLength(FoundDirs) - 1 do
    PythonPage.Add('この PC の Python ' + FoundVersions[I] + ' を使う: ' + FoundDirs[I]);
  PythonPage.Values[Prefer + 1] := True;
end;

// 選ばれた、この PC の Python のフォルダ(同梱を使うときは、空)
function ChosenDir: String;
var
  I: Integer;
begin
  Result := '';
  if PythonPage = nil then
    Exit;
  for I := 0 to GetArrayLength(FoundDirs) - 1 do
    if PythonPage.Values[I + 1] then
      Result := FoundDirs[I];
end;

function UseExistingPython: Boolean;
begin
  Result := ChosenDir <> '';
end;

function UseBundledPython: Boolean;
begin
  Result := not UseExistingPython;
end;

function PythonwPath(Param: String): String;
begin
  if UseExistingPython then
    Result := AddBackslash(ChosenDir) + 'pythonw.exe'
  else
    Result := ExpandConstant('{app}\python\pythonw.exe');
end;

function PythonExePath(Param: String): String;
begin
  if UseExistingPython then
    Result := AddBackslash(ChosenDir) + 'python.exe'
  else
    Result := ExpandConstant('{app}\python\python.exe');
end;

procedure RegisterPreviousData(PreviousDataKey: Integer);
begin
  SetPreviousData(PreviousDataKey, 'ExistingPython', ChosenDir);
end;

function ShouldInstallApp: Boolean;
var
  Existing: String;
begin
  Existing := ExpandConstant('{app}\m2ts_encoder.pyw');
  Result := (not FileExists(Existing)) or (not IsNewer(ReadAppVersion(Existing), '{#AppVersion}'));
end;
