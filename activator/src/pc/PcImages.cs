using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;

namespace Sitr.Activation
{
    internal static class PcImages
    {
        private static string Title { get { return I18n.T("صور سِتر"); } }
        private static string Unavailable { get { return I18n.T("تعذّر فتح معرض سِتر. تحقّق من تثبيت Microsoft Edge WebView2 Runtime وتحديثه."); } }
        private static bool registered, setupRunning;

        internal static async void Open(Window owner, string query)
        {
            try {
                using (var user = WindowsIdentity.GetCurrent()) {
                    if (user.IsSystem || new WindowsPrincipal(user).IsInRole(WindowsBuiltInRole.Administrator)) {
                        MessageBox.Show(owner, I18n.T("افتح سِتر دون صلاحيات المسؤول لاستخدام معرض الصور."), Title);
                        return;
                    }
                }
                if (setupRunning || PcBrowser.SearchUrl(query) == null) return;
                RegisterSdk();
                if (TryShowGallery(owner, query.Trim())) return;
                if (MessageBox.Show(owner, DesktopText.WebSetup, Title, MessageBoxButton.YesNo,
                        MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                setupRunning = true;
                try {
                    // Never keep or resubmit the search on behalf of the user after installation.
                    query = null;
                    if (!await Task.Run(() => RunSetup())) throw new InvalidOperationException();
                } finally { setupRunning = false; }
            } catch (Exception) {
                if (owner.IsVisible) MessageBox.Show(owner, Unavailable, Title);
            }
        }

        // Resolve only these exact SDK identities, before JIT-compiling any WebView2 code.
        private static void RegisterSdk()
        {
            if (registered) return;
            var sdk = new Dictionary<string, Assembly>(StringComparer.Ordinal);
            AppDomain.CurrentDomain.AssemblyResolve += delegate(object sender, ResolveEventArgs e) {
                Assembly value;
                return sdk.TryGetValue(e.Name, out value) ? value : null;
            };
            foreach (string part in new[] { "Core", "Wpf" }) {
                var assembly = Assembly.Load(Resource(part));
                sdk.Add(assembly.FullName, assembly);
            }
            registered = true;
        }

        private static byte[] Resource(string part)
        {
            using (var input = typeof(PcImages).Assembly.GetManifestResourceStream("Sitr.Web." + part))
            using (var bytes = new MemoryStream()) {
                input.CopyTo(bytes);
                return bytes.ToArray();
            }
        }

        [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
        private static bool TryShowGallery(Window owner, string query)
        {
            try { Gallery.EnsureLoader(); }
            catch (WebView2RuntimeNotFoundException) { return false; }
            new Gallery(owner, query).ShowDialog();
            return true;
        }

        private static bool LocalFolder(string path)
        {
            if (String.IsNullOrEmpty(path) || !Path.IsPathRooted(path) || path.StartsWith(@"\\") ||
                new DriveInfo(Path.GetPathRoot(path)).DriveType != DriveType.Fixed) return false;
            for (var dir = new DirectoryInfo(path); dir != null; dir = dir.Parent)
                if (!dir.Exists || (dir.Attributes & FileAttributes.ReparsePoint) != 0) return false;
            return true;
        }

        // The build verifies Microsoft's signature. Only run the identical embedded
        // bootstrapper, from a private directory, without arguments or elevation.
        private static bool RunSetup()
        {
            var bytes = Resource("Setup");
            var root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (!LocalFolder(root) || bytes.Length == 0) return false;
            var folder = Path.Combine(root, "Sitr-WebView2-" + Guid.NewGuid().ToString("N"));
            var file = Path.Combine(folder, "MicrosoftEdgeWebview2Setup.exe");
            var acl = new DirectorySecurity();
            acl.SetAccessRuleProtection(true, false);
            using (var identity = WindowsIdentity.GetCurrent())
                acl.AddAccessRule(new FileSystemAccessRule(identity.User, FileSystemRights.FullControl,
                    InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                    PropagationFlags.None, AccessControlType.Allow));
            if (Directory.Exists(folder)) return false;
            Directory.CreateDirectory(folder, acl);
            bool created = false;
            try {
                if (!LocalFolder(folder)) return false;
                using (var output = File.Open(file, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                    created = true;
                    output.Write(bytes, 0, bytes.Length);
                }
                using (var input = File.Open(file, FileMode.Open, FileAccess.Read, FileShare.Read))
                using (var reader = new BinaryReader(input)) {
                    if (!LocalFolder(folder) || (File.GetAttributes(file) & FileAttributes.ReparsePoint) != 0 ||
                        input.Length != bytes.Length || !reader.ReadBytes(bytes.Length).SequenceEqual(bytes)) return false;
                    using (var setup = Process.Start(new ProcessStartInfo(file) {
                        WorkingDirectory = folder, UseShellExecute = false
                    })) {
                        setup.WaitForExit();
                        return setup.ExitCode == 0;
                    }
                }
            } finally {
                try {
                    if (LocalFolder(folder)) {
                        if (created) File.Delete(file);
                        Directory.Delete(folder, false);
                    }
                } catch (IOException) { } catch (UnauthorizedAccessException) { }
            }
        }

        private static Dictionary<string, byte[]> Assets()
        {
            var files = new Dictionary<string, byte[]>(StringComparer.Ordinal);
            using (var input = typeof(PcImages).Assembly.GetManifestResourceStream("Sitr.apk"))
            using (var archive = new ZipArchive(input, ZipArchiveMode.Read)) {
                foreach (var name in new[] { "gallery.html", "gallery.css", "gallery.js", "vision.js" }) {
                    var entry = archive.GetEntry("assets/vision/" + name);
                    if (entry == null || entry.Length < 1 || entry.Length > 16 * 1024 * 1024)
                        throw new InvalidDataException();
                    using (var data = entry.Open())
                    using (var bytes = new MemoryStream((int)entry.Length)) {
                        data.CopyTo(bytes);
                        byte[] value = bytes.ToArray();
                        if (name == "gallery.html" || name == "gallery.js")
                            value = Encoding.UTF8.GetBytes(I18n.Gallery(Encoding.UTF8.GetString(value),name=="gallery.html"));
                        files.Add(name, value);
                    }
                }
            }
            return files;
        }

        private sealed class Gallery : Window
        {
            private const string Origin = "https://sitr.invalid";
            private const string Page = Origin + "/gallery.html";
            private const string Headers = "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n" +
                "Referrer-Policy: no-referrer\r\nCross-Origin-Resource-Policy: same-origin\r\n" +
                "Content-Security-Policy: frame-ancestors 'none'; frame-src 'none'; worker-src 'none'\r\n";
            private static readonly string Home = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Sitr", "Images");
            private static bool loaderPathSet;
            private readonly WebView2 view;
            private readonly TextBlock status;
            private readonly string query;
            private Dictionary<string, byte[]> assets;
            private string[] results;
            private bool closed, requested, navigated;

            // The native loader must be a real file. Match it to this process and
            // keep it locked against writes while the SDK loads the verified bytes.
            internal static void EnsureLoader()
            {
                var arch = !Environment.Is64BitProcess ? "x86" :
                    Environment.GetEnvironmentVariable("PROCESSOR_ARCHITECTURE") == "ARM64" ? "arm64" : "x64";
                var bytes = Resource(arch);
                var folder = Path.Combine(Home, typeof(CoreWebView2Environment).Assembly.GetName().Version.ToString(), arch);
                Directory.CreateDirectory(folder);
                var path = Path.Combine(folder, "WebView2Loader.dll");
                if (!File.Exists(path)) {
                    using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                        output.Write(bytes, 0, bytes.Length);
                }
                using (var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
                using (var reader = new BinaryReader(file)) {
                    if (file.Length != bytes.Length || !reader.ReadBytes(bytes.Length).SequenceEqual(bytes))
                        throw new InvalidDataException();
                    // A missing runtime still loads WebView2Loader.dll. Its path
                    // cannot be set again when the user retries after setup.
                    if (!loaderPathSet) {
                        CoreWebView2Environment.SetLoaderDllFolderPath(folder);
                        loaderPathSet = true;
                    }
                    CoreWebView2Environment.GetAvailableBrowserVersionString();
                }
            }

            internal Gallery(Window owner, string text)
            {
                Owner = owner;
                query = text;
                Title = PcImages.Title;
                WindowStartupLocation = WindowStartupLocation.CenterOwner;
                Width = Math.Min(960, SystemParameters.WorkArea.Width);
                Height = Math.Min(780, SystemParameters.WorkArea.Height);
                FlowDirection = I18n.Direction;
                var layout = new DockPanel { Margin = new Thickness(12) };
                var close = new Button { Content = I18n.T("إغلاق"), MinWidth = 100, MinHeight = 38, FontSize = 16,
                    HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 10, 0, 0) };
                close.Click += delegate { Close(); };
                DockPanel.SetDock(close, Dock.Bottom);
                layout.Children.Add(close);
                status = new TextBlock { Text = I18n.T("نجهّز فحص الصور على الحاسوب…"), FontSize = 17,
                    TextWrapping = TextWrapping.Wrap, Margin = new Thickness(12) };
                DockPanel.SetDock(status, Dock.Top);
                layout.Children.Add(status);
                view = new WebView2 { FlowDirection = FlowDirection.LeftToRight, AllowExternalDrop = false,
                    CreationProperties = new CoreWebView2CreationProperties {
                        UserDataFolder = Path.Combine(Home, "WebView2"), ProfileName = "Gallery", IsInPrivateModeEnabled = true
                    } };
                layout.Children.Add(view);
                Content = layout;
                Loaded += Initialize;
                Closed += delegate { closed = true; view.Dispose(); };
            }

            private async void Initialize(object sender, RoutedEventArgs args)
            {
                Loaded -= Initialize;
                try {
                    assets = await Task.Run(() => Assets());
                    if (closed) return;
                    await view.EnsureCoreWebView2Async();
                    if (closed) return;
                    var core = view.CoreWebView2;
                    if (!core.Profile.IsInPrivateModeEnabled) throw new InvalidOperationException();
                    var settings = core.Settings;
                    settings.AreHostObjectsAllowed = settings.IsWebMessageEnabled = false;
                    settings.AreDevToolsEnabled = settings.AreDefaultContextMenusEnabled = false;
                    settings.IsGeneralAutofillEnabled = settings.IsPasswordAutosaveEnabled = false;
                    settings.AreBrowserAcceleratorKeysEnabled = settings.IsBuiltInErrorPageEnabled = false;
                    settings.IsStatusBarEnabled = settings.IsSwipeNavigationEnabled = false;
                    core.NewWindowRequested += (s, e) => e.Handled = true;
                    core.DownloadStarting += (s, e) => e.Cancel = true;
                    core.LaunchingExternalUriScheme += (s, e) => e.Cancel = true;
                    core.PermissionRequested += (s, e) => e.State = CoreWebView2PermissionState.Deny;
                    core.FrameNavigationStarting += (s, e) => e.Cancel = true;
                    core.NavigationStarting += (s, e) => {
                        if (navigated || e.Uri != Page) e.Cancel = true;
                        else navigated = true;
                    };
                    core.ProcessFailed += delegate { Fail(); };
                    core.NavigationCompleted += (s, e) => {
                        if (!e.IsSuccess || core.Source != Page) Fail();
                        else status.Visibility = Visibility.Collapsed;
                    };
                    core.AddWebResourceRequestedFilter("*", CoreWebView2WebResourceContext.All,
                        CoreWebView2WebResourceRequestSourceKinds.All);
                    core.WebResourceRequested += Serve;
                    core.Navigate(Page);
                } catch (Exception) { Fail(); }
            }

            private void Fail()
            {
                if (closed) return;
                view.Visibility = Visibility.Collapsed;
                status.Visibility = Visibility.Visible;
                status.Text = Unavailable;
            }

            private async void Serve(object sender, CoreWebView2WebResourceRequestedEventArgs e)
            {
                try {
                    var env = view.CoreWebView2.Environment;
                    // No request falls through to the network, including failures.
                    e.Response = env.CreateWebResourceResponse(null, 403, "Forbidden", Headers);
                    string uri = e.Request.Uri;
                    if (closed || e.Request.Method != "GET" || !uri.StartsWith(Origin + "/", StringComparison.Ordinal)) return;
                    var headers = e.Request.Headers;
                    if (headers.Contains("Origin") && headers.GetHeader("Origin") != Origin) return;
                    using (e.GetDeferral()) {
                        string path = uri.Substring(Origin.Length + 1);
                        string type;
                        byte[] bytes;
                        if (assets.TryGetValue(path, out bytes)) {
                            type = path == "gallery.html" ? "text/html; charset=utf-8" :
                                path == "gallery.css" ? "text/css" : "text/javascript";
                        } else if (path == "count" && !requested) {
                            requested = true;
                            var list = await Task.Run(() => PcImageResults.Search(query));
                            if (closed || list == null || list.Count > 24) return;
                            results = list.ToArray();
                            bytes = Encoding.ASCII.GetBytes(results.Length.ToString(CultureInfo.InvariantCulture));
                            type = "application/json";
                        } else {
                            int index;
                            if (results == null || !path.StartsWith("tile/", StringComparison.Ordinal) ||
                                !Int32.TryParse(path.Substring(5), NumberStyles.None, CultureInfo.InvariantCulture, out index) ||
                                index < 0 || index >= results.Length || path != "tile/" + index.ToString(CultureInfo.InvariantCulture))
                                return;
                            string url = results[index];
                            if (String.IsNullOrEmpty(url)) return;
                            results[index] = null;
                            bytes = await Task.Run(() => PcImageResults.Thumbnail(url));
                            if (closed || bytes == null || bytes.Length < 4 || bytes[0] != 0xff || bytes[1] != 0xd8) return;
                            type = "image/jpeg";
                        }
                        e.Response = env.CreateWebResourceResponse(new MemoryStream(bytes, false), 200, "OK",
                            Headers + "Content-Type: " + type);
                    }
                } catch (Exception) { /* Return the denial, including on close during a download. */ }
            }
        }
    }
}
