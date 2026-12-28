using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Linq;
using System.Windows.Forms;
using QRCoder;

namespace AirBridgeWin;

public class MainForm : Form
{
    private readonly AppStore _store = AppStore.Shared;
    private readonly NetworkEngine _engine = NetworkEngine.Shared;

    private readonly List<string> _stagedFiles = new();
    private string _stagedText = "";

    private NotifyIcon _trayIcon;
    private bool _reallyExit;

    // Sidebar controls
    private Label _statusLabel;
    private PictureBox _qrBox;
    private TextBox _urlBox;
    private CheckBox _autoOpenUrlChk;
    private CheckBox _autoCopyChk;
    private CheckBox _notifyChk;
    private string _lastQrUrl = "";

    // Main controls
    private Label _dropLabel;
    private Label _stagedLabel;
    private Button _sendSharedBtn;
    private Button _clearStagedBtn;
    private FlowLayoutPanel _peersPanel;
    private ListView _historyList;
    private ListView _contactsList;

    public MainForm()
    {
        AutoScaleMode = AutoScaleMode.Dpi;
        Text = "灵犀隔空 · AirBridge (Windows)";
        Size = new Size(1060, 720);
        MinimumSize = new Size(920, 640);
        StartPosition = FormStartPosition.CenterScreen;
        Font = new Font("Microsoft YaHei UI", 9.5f);
        BackColor = Color.FromArgb(244, 246, 250);
        Icon = CreateAppIcon();

        BuildUi();
        SetupTray();
        WireEvents();

        _engine.Start();
        RefreshAllUi();
    }

    private void BuildUi()
    {
        // Avoid SplitContainer.SplitterDistance clamping bug on High-DPI Windows!
        // Use DockStyle.Left sidebar + DockStyle.Fill main TabControl.
        var side = new Panel
        {
            Dock = DockStyle.Left,
            Width = 300,
            BackColor = Color.White,
            Padding = new Padding(16),
            AutoScroll = true
        };

        var divider = new Panel
        {
            Dock = DockStyle.Left,
            Width = 1,
            BackColor = Color.FromArgb(226, 232, 240)
        };

        var tabs = new TabControl
        {
            Dock = DockStyle.Fill,
            Padding = new Point(14, 6)
        };

        // WinForms dock order: Fill first, then Left divider, then Left sidebar
        Controls.Add(tabs);
        Controls.Add(divider);
        Controls.Add(side);

        // ===== LEFT SIDEBAR (DPI-safe vertical FlowLayoutPanel) =====
        var sideFlow = new FlowLayoutPanel
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false
        };
        side.Controls.Add(sideFlow);

        const int sideInnerW = 260;

        var titleLbl = new Label
        {
            Text = "灵犀隔空 AirBridge",
            Font = new Font("Microsoft YaHei UI", 13.5f, FontStyle.Bold),
            ForeColor = Color.FromArgb(15, 23, 42),
            AutoSize = true,
            Margin = new Padding(0, 0, 0, 4)
        };
        sideFlow.Controls.Add(titleLbl);

        _statusLabel = new Label
        {
            Text = "● 正在启动局域网服务...",
            ForeColor = Color.FromArgb(22, 163, 74),
            AutoSize = true,
            Margin = new Padding(0, 0, 0, 12)
        };
        sideFlow.Controls.Add(_statusLabel);

        var qrHint = new Label
        {
            Text = "iPhone / 手机免安装直连二维码",
            Font = new Font("Microsoft YaHei UI", 8.5f, FontStyle.Bold),
            ForeColor = Color.FromArgb(100, 116, 139),
            AutoSize = true,
            Margin = new Padding(0, 0, 0, 6)
        };
        sideFlow.Controls.Add(qrHint);

        var qrHost = new Panel
        {
            Width = sideInnerW,
            Height = 186,
            Margin = new Padding(0, 0, 0, 8)
        };
        _qrBox = new PictureBox
        {
            Size = new Size(180, 180),
            Location = new Point((sideInnerW - 180) / 2, 2),
            SizeMode = PictureBoxSizeMode.Zoom,
            BackColor = Color.White,
            BorderStyle = BorderStyle.FixedSingle
        };
        qrHost.Controls.Add(_qrBox);
        sideFlow.Controls.Add(qrHost);

        _urlBox = new TextBox
        {
            Width = sideInnerW,
            ReadOnly = true,
            Font = new Font("Consolas", 9.5f),
            BackColor = Color.FromArgb(241, 245, 249),
            Margin = new Padding(0, 0, 0, 8)
        };
        sideFlow.Controls.Add(_urlBox);

        var btnPair = new TableLayoutPanel
        {
            Width = sideInnerW,
            Height = 36,
            ColumnCount = 2,
            RowCount = 1,
            Margin = new Padding(0, 0, 0, 8)
        };
        btnPair.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));
        btnPair.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));

        var copyUrlBtn = MakeButton("复制直连地址", 0, 0, 120, 32, Color.FromArgb(10, 132, 255), Color.White);
        copyUrlBtn.Dock = DockStyle.Fill;
        copyUrlBtn.Margin = new Padding(0, 0, 4, 0);
        copyUrlBtn.Click += (_, _) =>
        {
            SafeCopyClipboard(_store.BestUrl);
            ShowBalloon("灵犀隔空", $"已复制局域网地址：{_store.BestUrl}");
        };

        var openDirBtn = MakeButton("接收目录", 0, 0, 120, 32, Color.FromArgb(226, 232, 240), Color.FromArgb(15, 23, 42));
        openDirBtn.Dock = DockStyle.Fill;
        openDirBtn.Margin = new Padding(4, 0, 0, 0);
        openDirBtn.Click += (_, _) =>
        {
            try { Process.Start(new ProcessStartInfo(_store.DownloadsDir) { UseShellExecute = true }); } catch { }
        };

        btnPair.Controls.Add(copyUrlBtn, 0, 0);
        btnPair.Controls.Add(openDirBtn, 1, 0);
        sideFlow.Controls.Add(btnPair);

        var refreshBtn = MakeButton("刷新广播并搜索手机", 0, 0, sideInnerW, 34, Color.FromArgb(239, 246, 255), Color.FromArgb(10, 132, 255));
        refreshBtn.Margin = new Padding(0, 0, 0, 6);
        refreshBtn.Click += (_, _) =>
        {
            _engine.RefreshIp();
            _engine.BroadcastNow();
            RefreshAllUi();
        };
        sideFlow.Controls.Add(refreshBtn);

        var fwBtn = MakeButton("手机搜不到？一键放行防火墙", 0, 0, sideInnerW, 32, Color.FromArgb(254, 243, 199), Color.FromArgb(146, 64, 14));
        fwBtn.Margin = new Padding(0, 0, 0, 12);
        fwBtn.Click += (_, _) => AllowWindowsFirewallPorts();
        sideFlow.Controls.Add(fwBtn);

        var optGroup = new GroupBox
        {
            Text = "自动化设置",
            Width = sideInnerW,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            Padding = new Padding(10, 8, 10, 10),
            Margin = new Padding(0, 0, 0, 10)
        };
        var optFlow = new FlowLayoutPanel
        {
            Dock = DockStyle.Fill,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false
        };
        _autoOpenUrlChk = new CheckBox
        {
            Text = "收到网址自动在浏览器弹开",
            Checked = _store.Settings.AutoOpenUrls,
            AutoSize = true,
            Margin = new Padding(0, 2, 0, 4)
        };
        _autoOpenUrlChk.CheckedChanged += (_, _) => _store.UpdateSettings(s => s.AutoOpenUrls = _autoOpenUrlChk.Checked);

        _autoCopyChk = new CheckBox
        {
            Text = "收到文字自动写入剪贴板",
            Checked = _store.Settings.AutoCopyText,
            AutoSize = true,
            Margin = new Padding(0, 2, 0, 4)
        };
        _autoCopyChk.CheckedChanged += (_, _) => _store.UpdateSettings(s => s.AutoCopyText = _autoCopyChk.Checked);

        _notifyChk = new CheckBox
        {
            Text = "收发时弹出桌面通知",
            Checked = _store.Settings.ShowNotifications,
            AutoSize = true,
            Margin = new Padding(0, 2, 0, 2)
        };
        _notifyChk.CheckedChanged += (_, _) => _store.UpdateSettings(s => s.ShowNotifications = _notifyChk.Checked);

        optFlow.Controls.AddRange(new Control[] { _autoOpenUrlChk, _autoCopyChk, _notifyChk });
        optGroup.Controls.Add(optFlow);
        sideFlow.Controls.Add(optGroup);

        var tipLbl = new Label
        {
            Text = "提示：首次运行如弹出防火墙，请允许「专用网络」。关闭窗口将最小化到右下角托盘继续待命。",
            ForeColor = Color.FromArgb(100, 116, 139),
            Font = new Font("Microsoft YaHei UI", 8f),
            AutoSize = true,
            MaximumSize = new Size(sideInnerW, 0)
        };
        sideFlow.Controls.Add(tipLbl);

        // ===== RIGHT TABS =====
        var tabSend = new TabPage("隔空传输") { BackColor = Color.FromArgb(244, 246, 250), Padding = new Padding(14) };
        var tabHistory = new TabPage("传输记录") { BackColor = Color.FromArgb(244, 246, 250), Padding = new Padding(14) };
        var tabContacts = new TabPage("我的联络人") { BackColor = Color.FromArgb(244, 246, 250), Padding = new Padding(14) };
        tabs.TabPages.AddRange(new[] { tabSend, tabHistory, tabContacts });

        BuildSendTab(tabSend);
        BuildHistoryTab(tabHistory);
        BuildContactsTab(tabContacts);
    }

    private void BuildSendTab(TabPage page)
    {
        var dropPanel = new Panel
        {
            Dock = DockStyle.Top,
            Height = 160,
            BackColor = Color.White,
            AllowDrop = true,
            Padding = new Padding(16)
        };
        dropPanel.DragEnter += (_, e) =>
        {
            if (e.Data != null && e.Data.GetDataPresent(DataFormats.FileDrop))
                e.Effect = DragDropEffects.Copy;
        };
        dropPanel.DragDrop += (_, e) =>
        {
            if (e.Data?.GetData(DataFormats.FileDrop) is string[] files)
            {
                foreach (var f in files)
                {
                    if (File.Exists(f) && !_stagedFiles.Contains(f))
                        _stagedFiles.Add(f);
                }
                UpdateStagedUi();
            }
        };

        _dropLabel = new Label
        {
            Text = "⚡ 把任意文件、照片、视频直接拖到这里（零拷贝，不增加本地副本）",
            Font = new Font("Microsoft YaHei UI", 10.5f, FontStyle.Bold),
            ForeColor = Color.FromArgb(10, 132, 255),
            TextAlign = ContentAlignment.MiddleCenter,
            Dock = DockStyle.Top,
            Height = 46,
            BackColor = Color.FromArgb(239, 246, 255),
            BorderStyle = BorderStyle.FixedSingle
        };
        dropPanel.Controls.Add(_dropLabel);

        var btnBar = new FlowLayoutPanel
        {
            Dock = DockStyle.Top,
            Height = 44,
            Padding = new Padding(0, 8, 0, 0)
        };
        var pickFileBtn = MakeButton("选择媒体 / 文件", 0, 0, 138, 32, Color.FromArgb(10, 132, 255), Color.White);
        pickFileBtn.Click += (_, _) => PickFiles();

        var clipBtn = MakeButton("载入剪贴板", 0, 0, 110, 32, Color.FromArgb(226, 232, 240), Color.FromArgb(15, 23, 42));
        clipBtn.Click += (_, _) =>
        {
            try
            {
                if (Clipboard.ContainsText())
                {
                    _stagedText = Clipboard.GetText().Trim();
                    UpdateStagedUi();
                }
                else
                {
                    MessageBox.Show("Windows 剪贴板里暂时没有文字。", "提示");
                }
            }
            catch { }
        };

        var writeTextBtn = MakeButton("写文字 / 网址", 0, 0, 116, 32, Color.FromArgb(226, 232, 240), Color.FromArgb(15, 23, 42));
        writeTextBtn.Click += (_, _) => PromptTextInput();

        _clearStagedBtn = MakeButton("清空", 0, 0, 70, 32, Color.FromArgb(254, 226, 226), Color.FromArgb(185, 28, 28));
        _clearStagedBtn.Visible = false;
        _clearStagedBtn.Click += (_, _) =>
        {
            _stagedFiles.Clear();
            _stagedText = "";
            UpdateStagedUi();
        };

        btnBar.Controls.AddRange(new Control[] { pickFileBtn, clipBtn, writeTextBtn, _clearStagedBtn });
        dropPanel.Controls.Add(btnBar);
        btnBar.BringToFront();

        var stagedRow = new Panel
        {
            Dock = DockStyle.Bottom,
            Height = 38
        };
        _stagedLabel = new Label
        {
            Text = "选好文件或文字后，点击右侧按钮推送给全部手机，或在下方点指定设备发送。",
            ForeColor = Color.FromArgb(71, 85, 105),
            AutoSize = false,
            Dock = DockStyle.Fill,
            TextAlign = ContentAlignment.MiddleLeft
        };
        _sendSharedBtn = MakeButton("发到三端共享池（iPhone / 安卓均可领）", 0, 0, 260, 34, Color.FromArgb(22, 163, 74), Color.White);
        _sendSharedBtn.Dock = DockStyle.Right;
        _sendSharedBtn.Enabled = false;
        _sendSharedBtn.Click += (_, _) => SendStagedTo("*", "所有手机（共享池）", true);

        stagedRow.Controls.Add(_stagedLabel);
        stagedRow.Controls.Add(_sendSharedBtn);
        dropPanel.Controls.Add(stagedRow);

        var peersHeader = new Label
        {
            Text = "已登记联络人与当前局域网在线设备",
            Font = new Font("Microsoft YaHei UI", 10.5f, FontStyle.Bold),
            ForeColor = Color.FromArgb(15, 23, 42),
            Dock = DockStyle.Top,
            Height = 34,
            TextAlign = ContentAlignment.BottomLeft
        };

        _peersPanel = new FlowLayoutPanel
        {
            Dock = DockStyle.Fill,
            AutoScroll = true,
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false,
            Padding = new Padding(0, 8, 0, 0)
        };

        page.Controls.Add(_peersPanel);
        page.Controls.Add(peersHeader);
        page.Controls.Add(dropPanel);
    }

    private void BuildHistoryTab(TabPage page)
    {
        var topBar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 40 };
        var openFileBtn = MakeButton("在资源管理器显示", 0, 0, 140, 32, Color.FromArgb(10, 132, 255), Color.White);
        openFileBtn.Click += (_, _) => OpenSelectedHistoryItem();

        var forwardBtn = MakeButton("转发给所有手机", 0, 0, 130, 32, Color.FromArgb(22, 163, 74), Color.White);
        forwardBtn.Click += (_, _) => ForwardSelectedHistoryItem();

        var copyTextBtn = MakeButton("复制文字", 0, 0, 96, 32, Color.FromArgb(226, 232, 240), Color.FromArgb(15, 23, 42));
        copyTextBtn.Click += (_, _) => CopySelectedHistoryText();

        var delBtn = MakeButton("删除记录（不删本地文件）", 0, 0, 180, 32, Color.FromArgb(254, 226, 226), Color.FromArgb(185, 28, 28));
        delBtn.Click += (_, _) => DeleteSelectedHistoryRecord();

        topBar.Controls.AddRange(new Control[] { openFileBtn, forwardBtn, copyTextBtn, delBtn });

        _historyList = new ListView
        {
            Dock = DockStyle.Fill,
            View = View.Details,
            FullRowSelect = true,
            GridLines = true,
            BackColor = Color.White
        };
        _historyList.Columns.Add("方向", 130);
        _historyList.Columns.Add("文件名 / 文本内容", 320);
        _historyList.Columns.Add("大小", 90);
        _historyList.Columns.Add("时间", 90);

        page.Controls.Add(_historyList);
        page.Controls.Add(topBar);
    }

    private void BuildContactsTab(TabPage page)
    {
        var topBar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 40 };
        var removeBtn = MakeButton("移除选中联络人", 0, 0, 138, 32, Color.FromArgb(254, 226, 226), Color.FromArgb(185, 28, 28));
        removeBtn.Click += (_, _) =>
        {
            if (_contactsList.SelectedItems.Count == 0) return;
            var id = _contactsList.SelectedItems[0].Tag as string;
            if (!string.IsNullOrEmpty(id)) _store.RemoveContact(id);
        };
        topBar.Controls.Add(removeBtn);

        _contactsList = new ListView
        {
            Dock = DockStyle.Fill,
            View = View.Details,
            FullRowSelect = true,
            GridLines = true,
            BackColor = Color.White
        };
        _contactsList.Columns.Add("备注名称", 180);
        _contactsList.Columns.Add("设备类型", 180);
        _contactsList.Columns.Add("最近局域网 IP", 140);
        _contactsList.Columns.Add("状态", 110);

        page.Controls.Add(_contactsList);
        page.Controls.Add(topBar);
    }

    private void SetupTray()
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("打开灵犀隔空主窗口", null, (_, _) => ShowMainWindow());
        menu.Items.Add("复制局域网直连地址", null, (_, _) => SafeCopyClipboard(_store.BestUrl));
        menu.Items.Add("打开接收文件夹 (下载\\AirBridge)", null, (_, _) =>
        {
            try { Process.Start(new ProcessStartInfo(_store.DownloadsDir) { UseShellExecute = true }); } catch { }
        });
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("彻底退出灵犀隔空", null, (_, _) =>
        {
            _reallyExit = true;
            _engine.Stop();
            _trayIcon.Visible = false;
            Application.Exit();
        });

        _trayIcon = new NotifyIcon
        {
            Text = "灵犀隔空 · AirBridge",
            Icon = Icon,
            Visible = true,
            ContextMenuStrip = menu
        };
        _trayIcon.DoubleClick += (_, _) => ShowMainWindow();
    }

    private void WireEvents()
    {
        _store.StateChanged += () => SafeUi(RefreshAllUi);
        _store.PostTransferContactOffer += peer => SafeUi(() => OfferAddContactDialog(peer));
        _engine.OnNotification = (title, body) => SafeUi(() => ShowBalloon(title, body));
        _engine.OnCopyToClipboard = text => SafeUi(() => SafeCopyClipboard(text));

        FormClosing += (_, e) =>
        {
            if (!_reallyExit && e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                Hide();
                ShowBalloon("灵犀隔空已转入后台托盘", "手机随时可继续给本电脑传文件或网页，双击托盘图标重新打开窗口。");
            }
        };
    }

    private void ShowMainWindow()
    {
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    private void SafeUi(Action action)
    {
        if (IsDisposed) return;
        if (InvokeRequired) BeginInvoke(action);
        else action();
    }

    private void RefreshAllUi()
    {
        _statusLabel.Text = _store.IsServerRunning
            ? $"● 服务在线 · 端口 {_store.Settings.Port}"
            : "● 正在启动或端口被占用";
        _statusLabel.ForeColor = _store.IsServerRunning
            ? Color.FromArgb(22, 163, 74)
            : Color.FromArgb(217, 119, 6);

        var url = _store.BestUrl;
        _urlBox.Text = url;
        if (url != _lastQrUrl)
        {
            _lastQrUrl = url;
            UpdateQrImage(url);
        }

        var (contacts, peers, transfers) = _store.Snapshot();
        RebuildPeersPanel(contacts, peers);
        RebuildHistoryList(transfers);
        RebuildContactsList(contacts);
    }

    private void RebuildPeersPanel(List<WinTrustedContact> contacts, List<WinNearbyPeer> peers)
    {
        _peersPanel.SuspendLayout();
        _peersPanel.Controls.Clear();

        var contactIds = contacts.Select(c => c.Id).ToHashSet();
        var guests = peers.Where(p => !p.IsTrustedContact && !contactIds.Contains(p.Id)).ToList();

        if (contacts.Count == 0 && guests.Count == 0)
        {
            _peersPanel.Controls.Add(new Label
            {
                Text = "暂未发现其他在线手机：\n• 三星/安卓手机：打开「灵犀隔空」App，会自动发现本电脑并建立双向通道（开着 VPN 也能双向互传）。\n• iPhone：用系统相机扫左侧二维码或在 Safari 打开左侧地址，立刻上线双向互传。",
                ForeColor = Color.FromArgb(100, 116, 139),
                AutoSize = true,
                MaximumSize = new Size(620, 0),
                Padding = new Padding(4)
            });
        }
        else
        {
            foreach (var c in contacts)
            {
                bool online = _store.IsOnline(c.Id) || peers.Any(p => p.Id == c.Id || p.Ip == c.LastIp);
                _peersPanel.Controls.Add(CreatePeerCard(
                    title: $"★ {c.Name}（已登记联络人）",
                    subtitle: online ? $"在线直连 · {c.DeviceModel}" : $"{c.DeviceModel} · {c.LastIp ?? "局域网"}",
                    online: online,
                    showAddContact: false,
                    onSend: () => SendStagedTo(c.Id, c.Name, true),
                    onAddContact: null
                ));
            }
            foreach (var p in guests)
            {
                _peersPanel.Controls.Add(CreatePeerCard(
                    title: p.Name,
                    subtitle: $"{p.DeviceModel} · {p.Ip}",
                    online: true,
                    showAddContact: true,
                    onSend: () => SendStagedTo(p.Id, p.Name, false),
                    onAddContact: () => _store.PromoteToContact(p.Id, p.Name, p.DeviceModel, p.Token, p.Ip, p.Port > 0 ? p.Port : null, p.Kind)
                ));
            }
        }

        _peersPanel.ResumeLayout();
    }

    private Panel CreatePeerCard(string title, string subtitle, bool online, bool showAddContact, Action onSend, Action onAddContact)
    {
        var card = new Panel
        {
            Width = 640,
            Height = 64,
            BackColor = Color.White,
            Margin = new Padding(0, 0, 0, 8),
            Padding = new Padding(12)
        };
        var titleLbl = new Label
        {
            Text = title,
            Font = new Font("Microsoft YaHei UI", 10f, FontStyle.Bold),
            ForeColor = Color.FromArgb(15, 23, 42),
            AutoSize = true,
            Location = new Point(14, 10)
        };
        var subLbl = new Label
        {
            Text = subtitle,
            Font = new Font("Microsoft YaHei UI", 8.5f),
            ForeColor = online ? Color.FromArgb(22, 163, 74) : Color.FromArgb(100, 116, 139),
            AutoSize = true,
            Location = new Point(14, 34)
        };
        var sendBtn = MakeButton("发送给它", 530, 16, 94, 32, Color.FromArgb(10, 132, 255), Color.White);
        sendBtn.Click += (_, _) => onSend();

        card.Controls.AddRange(new Control[] { titleLbl, subLbl, sendBtn });

        if (showAddContact && onAddContact != null)
        {
            var addBtn = MakeButton("+ 联络人", 434, 16, 88, 32, Color.FromArgb(226, 232, 240), Color.FromArgb(15, 23, 42));
            addBtn.Click += (_, _) => onAddContact();
            card.Controls.Add(addBtn);
        }
        return card;
    }

    private void RebuildHistoryList(List<WinTransferItem> transfers)
    {
        _historyList.BeginUpdate();
        _historyList.Items.Clear();
        foreach (var t in transfers)
        {
            var dir = t.Direction == WinTransferDirection.Incoming ? $"{t.ContactName} → 电脑" : $"电脑 → {t.ContactName}";
            var name = t.Kind == WinTransferKind.Text ? (t.TextContent ?? "") : t.FileName;
            var lvi = new ListViewItem(dir) { Tag = t };
            lvi.SubItems.Add(name);
            lvi.SubItems.Add(AppStore.FormatBytes(t.SizeBytes));
            lvi.SubItems.Add(t.CreatedAt.ToLocalTime().ToString("HH:mm:ss"));
            _historyList.Items.Add(lvi);
        }
        _historyList.EndUpdate();
    }

    private void RebuildContactsList(List<WinTrustedContact> contacts)
    {
        _contactsList.BeginUpdate();
        _contactsList.Items.Clear();
        foreach (var c in contacts)
        {
            var lvi = new ListViewItem(c.Name) { Tag = c.Id };
            lvi.SubItems.Add(c.DeviceModel);
            lvi.SubItems.Add(c.LastIp ?? "-");
            lvi.SubItems.Add(_store.IsOnline(c.Id) ? "在线" : "已登记");
            _contactsList.Items.Add(lvi);
        }
        _contactsList.EndUpdate();
    }

    private void PickFiles()
    {
        using var dlg = new OpenFileDialog
        {
            Title = "选择要发送的照片、视频或任意文件（零拷贝原图发送）",
            Multiselect = true
        };
        if (dlg.ShowDialog(this) == DialogResult.OK)
        {
            foreach (var f in dlg.FileNames)
            {
                if (!_stagedFiles.Contains(f)) _stagedFiles.Add(f);
            }
            UpdateStagedUi();
        }
    }

    private void PromptTextInput()
    {
        using var dlg = new Form
        {
            Text = "输入要发送的文字或网页链接",
            Size = new Size(460, 240),
            StartPosition = FormStartPosition.CenterParent,
            FormBorderStyle = FormBorderStyle.FixedDialog,
            MaximizeBox = false,
            MinimizeBox = false
        };
        var tb = new TextBox
        {
            Multiline = true,
            Text = _stagedText,
            Location = new Point(14, 14),
            Size = new Size(416, 130),
            ScrollBars = ScrollBars.Vertical
        };
        var ok = MakeButton("放入待发栏", 320, 156, 110, 32, Color.FromArgb(10, 132, 255), Color.White);
        ok.DialogResult = DialogResult.OK;
        dlg.Controls.AddRange(new Control[] { tb, ok });
        dlg.AcceptButton = ok;
        if (dlg.ShowDialog(this) == DialogResult.OK)
        {
            _stagedText = tb.Text.Trim();
            UpdateStagedUi();
        }
    }

    private void UpdateStagedUi()
    {
        int count = _stagedFiles.Count + (string.IsNullOrWhiteSpace(_stagedText) ? 0 : 1);
        _sendSharedBtn.Enabled = count > 0;
        _clearStagedBtn.Visible = count > 0;
        if (count == 0)
        {
            _stagedLabel.Text = "选好文件或文字后，点击右侧按钮推送给全部手机，或在下方点指定设备发送。";
            _stagedLabel.ForeColor = Color.FromArgb(71, 85, 105);
        }
        else
        {
            var parts = new List<string>();
            if (_stagedFiles.Count > 0) parts.Add($"{_stagedFiles.Count} 个本地文件（零拷贝）");
            if (!string.IsNullOrWhiteSpace(_stagedText)) parts.Add("1 段文字");
            _stagedLabel.Text = $"✓ 已备好 {string.Join(" + ", parts)}，立即点击发送！";
            _stagedLabel.ForeColor = Color.FromArgb(22, 163, 74);
        }
    }

    private void SendStagedTo(string targetId, string targetName, bool isTrusted)
    {
        if (_stagedFiles.Count == 0 && string.IsNullOrWhiteSpace(_stagedText))
        {
            MessageBox.Show("请先拖入文件、选择文件或载入剪贴板文字。", "提示");
            return;
        }
        int sent = 0;
        if (!string.IsNullOrWhiteSpace(_stagedText))
        {
            _store.QueueOutgoingText(targetId, targetName, isTrusted, _stagedText);
            sent++;
        }
        foreach (var path in _stagedFiles)
        {
            if (_store.QueueOutgoingFile(targetId, targetName, isTrusted, path) != null)
                sent++;
        }
        _stagedFiles.Clear();
        _stagedText = "";
        UpdateStagedUi();
        ShowBalloon("灵犀隔空 · 已发送", $"已推送 {sent} 项给 {targetName}（手机会自动拉取或实时弹出）");
    }

    private void AllowWindowsFirewallPorts()
    {
        try
        {
            int port = _store.Settings.Port;
            var cmd = $"/c netsh advfirewall firewall delete rule name=\"AirBridge TCP\" & netsh advfirewall firewall delete rule name=\"AirBridge UDP\" & netsh advfirewall firewall add rule name=\"AirBridge TCP\" dir=in action=allow protocol=TCP localport={port} profile=any & netsh advfirewall firewall add rule name=\"AirBridge UDP\" dir=in action=allow protocol=UDP localport=45876 profile=any";
            var psi = new ProcessStartInfo("cmd.exe", cmd)
            {
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = ProcessWindowStyle.Hidden
            };
            var p = Process.Start(psi);
            p?.WaitForExit(10000);
            _engine.BroadcastNow();
            MessageBox.Show(this, $"已放行 Windows 防火墙 TCP {port} 和 UDP 45876 端口（专用+公用网络均已允许），现在在手机点刷新搜索即可立刻发现本电脑！", "放行成功", MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"未完成放行（如取消了管理员授权）：{ex.Message}", "提示");
        }
    }

    private void OfferAddContactDialog(WinNearbyPeer peer)
    {
        var res = MessageBox.Show(
            this,
            $"刚与「{peer.Name} ({peer.Ip})」完成了传输。\n是否将其登记为永久联络人（置顶显示、免确认自动收发）？",
            "添加为联络人？",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Question
        );
        if (res == DialogResult.Yes)
        {
            _store.PromoteToContact(peer.Id, peer.Name, peer.DeviceModel, peer.Token, peer.Ip, peer.Port > 0 ? peer.Port : null, peer.Kind);
        }
    }

    private void OpenSelectedHistoryItem()
    {
        if (_historyList.SelectedItems.Count == 0) return;
        if (_historyList.SelectedItems[0].Tag is not WinTransferItem item) return;
        if (item.Kind == WinTransferKind.Text)
        {
            var url = NetworkEngine.ExtractFirstUrl(item.TextContent);
            if (url != null) Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
            return;
        }
        if (!string.IsNullOrEmpty(item.LocalPath) && File.Exists(item.LocalPath))
        {
            Process.Start("explorer.exe", $"/select,\"{item.LocalPath}\"");
        }
    }

    private void ForwardSelectedHistoryItem()
    {
        if (_historyList.SelectedItems.Count == 0) return;
        if (_historyList.SelectedItems[0].Tag is not WinTransferItem item) return;
        _store.ForwardItemToAllPhones(item);
        ShowBalloon("灵犀隔空", "已转发到三端共享池，手机可立即接收！");
    }

    private void CopySelectedHistoryText()
    {
        if (_historyList.SelectedItems.Count == 0) return;
        if (_historyList.SelectedItems[0].Tag is not WinTransferItem item) return;
        if (!string.IsNullOrEmpty(item.TextContent))
        {
            SafeCopyClipboard(item.TextContent);
            ShowBalloon("灵犀隔空", "已复制到 Windows 剪贴板");
        }
    }

    private void DeleteSelectedHistoryRecord()
    {
        if (_historyList.SelectedItems.Count == 0) return;
        if (_historyList.SelectedItems[0].Tag is not WinTransferItem item) return;
        _store.DeleteTransferRecord(item.Id);
    }

    private void UpdateQrImage(string url)
    {
        try
        {
            using var gen = new QRCodeGenerator();
            using var data = gen.CreateQrCode(url, QRCodeGenerator.ECCLevel.M);
            using var qr = new BitmapByteQRCode(data);
            var bytes = qr.GetGraphic(8);
            using var ms = new MemoryStream(bytes);
            var old = _qrBox.Image;
            _qrBox.Image = new Bitmap(ms);
            old?.Dispose();
        }
        catch { }
    }

    private void ShowBalloon(string title, string body)
    {
        if (!_store.Settings.ShowNotifications || _trayIcon == null) return;
        _trayIcon.ShowBalloonTip(3000, title, body, ToolTipIcon.Info);
    }

    private static void SafeCopyClipboard(string text)
    {
        try
        {
            if (!string.IsNullOrEmpty(text)) Clipboard.SetText(text);
        }
        catch { }
    }

    private static Button MakeButton(string text, int x, int y, int w, int h, Color bg, Color fg)
    {
        return new Button
        {
            Text = text,
            Location = new Point(x, y),
            Size = new Size(w, h),
            BackColor = bg,
            ForeColor = fg,
            FlatStyle = FlatStyle.Flat,
            Cursor = Cursors.Hand
        };
    }

    private static Icon CreateAppIcon()
    {
        using var bmp = new Bitmap(64, 64);
        using var g = Graphics.FromImage(bmp);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        using var brush = new LinearGradientBrush(
            new Rectangle(0, 0, 64, 64),
            Color.FromArgb(10, 132, 255),
            Color.FromArgb(37, 99, 235),
            45f);
        g.FillRectangle(brush, 0, 0, 64, 64);
        using var pen = new Pen(Color.White, 4.5f) { StartCap = LineCap.Round, EndCap = LineCap.Round };
        g.DrawArc(pen, 12, 12, 40, 40, 145, 250);
        g.DrawArc(pen, 20, 20, 24, 24, 145, 250);
        g.FillEllipse(Brushes.White, 27, 27, 10, 10);
        return Icon.FromHandle(bmp.GetHicon());
    }
}
