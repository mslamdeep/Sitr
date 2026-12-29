using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Cache;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;

namespace Sitr.Activation
{
    internal static class GoogleTools
    {
        private static readonly string[] Files = { "adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll" };
        // Windows platform-tools 37.0.4, independently Authenticode-verified. Pins are per filename.
        private static readonly string[] Known = {
            "850DE62FF164027A78F23F4FF3E38B1C0B697D84B3271E72F27C345AAC02BB5A",
            "440711D973A1BEC0AA50BA6CC9092C6B20FCC9CABBD96774630EF1EAA3F93E9F",
            "FBDD4B8E9646DF7C8BFBEFAE742727FEB0EC23A364C33885DE62DAB86AF902A5"
        };
        private const int MiB = 1024 * 1024;
        private const int ArchiveLimit = 64 * MiB;
        // Keep the one-click path at the same release as the three component pins.
        private const string OfficialUrl = "https://dl.google.com/android/repository/platform-tools_r37.0.4-win.zip";
        private const string OfficialDigest = "03970B47FA3FA4115287C1ED1A47226BBEE4D7AF467ABF42B31DDCDBAC02722A";
        private static string InvalidTools { get { return I18n.T("تعذّر التحقّق من أدوات Google. اختر حزمة Platform Tools الرسمية لويندوز."); } }
        private static string InvalidArchive { get { return I18n.T("حزمة الأدوات ناقصة أو غير آمنة. اختر ملف ZIP الأصلي من Google."); } }

        private static string Local
        {
            get { return Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData); }
        }

        private static string Imports
        {
            get { return Path.Combine(Absolute(Local), "Sitr", "PlatformTools"); }
        }

        internal static string Find()
        {
            string[] roots = {
                String.IsNullOrEmpty(Local) ? null : Path.Combine(Local, "Android", "Sdk"),
                Environment.GetEnvironmentVariable("ANDROID_HOME"),
                Environment.GetEnvironmentVariable("ANDROID_SDK_ROOT"),
                AppDomain.CurrentDomain.BaseDirectory
            };
            foreach (string root in roots)
            {
                if (String.IsNullOrWhiteSpace(root)) continue;
                try
                {
                    string candidate = Path.Combine(Absolute(root), "platform-tools", Files[0]);
                    if (Trusted(candidate)) return candidate;
                }
                catch (Exception) { /* A missing or malformed SDK setting is not a search path. */ }
            }
            try
            {
                string root = Imports;
                if (!Directory.Exists(root) || !SafeParents(root)) return null;
                DirectoryInfo[] folders = new DirectoryInfo(root).GetDirectories();
                Array.Sort(folders, (a, b) => b.LastWriteTimeUtc.CompareTo(a.LastWriteTimeUtc));
                foreach (DirectoryInfo folder in folders)
                {
                    // Committed imports are named by the digest of the selected ZIP.
                    if (folder.Name.Length != 64 || !Array.TrueForAll(folder.Name.ToCharArray(), Uri.IsHexDigit))
                        continue;
                    string candidate = Path.Combine(folder.FullName, Files[0]);
                    if (Trusted(candidate)) return candidate;
                }
            }
            catch (Exception) { /* No usable local import. */ }
            return null;
        }

        // Called only after the user explicitly accepts Google's terms. Discovery never downloads.
        internal static string DownloadOfficial()
        {
            try
            {
                var request = (HttpWebRequest)WebRequest.Create(OfficialUrl);
                request.AllowAutoRedirect = false;
                request.CachePolicy = new RequestCachePolicy(RequestCacheLevel.NoCacheNoStore);
                request.Timeout = 12000;
                request.ReadWriteTimeout = 8000;
                request.Headers[HttpRequestHeader.AcceptEncoding] = "identity";
                using (var deadline = new System.Threading.Timer(_ => request.Abort(), null, 45000, -1))
                using (var response = (HttpWebResponse)request.GetResponse())
                {
                    long size = response.ContentLength;
                    if (response.StatusCode != HttpStatusCode.OK || size == 0 || size > ArchiveLimit)
                        throw new InvalidDataException();
                    using (var input = response.GetResponseStream())
                    using (var data = new MemoryStream(size > 0 ? (int)size : 0))
                    {
                        byte[] buffer = new byte[65536];
                        int count;
                        while ((count = input.Read(buffer, 0, buffer.Length)) != 0)
                        {
                            if (data.Length + count > ArchiveLimit) throw new InvalidDataException();
                            data.Write(buffer, 0, count);
                        }
                        if (size >= 0 && data.Length != size) throw new InvalidDataException();
                        data.Position = 0;
                        return ImportArchive(data, OfficialDigest);
                    }
                }
            }
            catch (WebException e)
            {
                if (e.Response != null) e.Response.Close();
                throw new InvalidOperationException(InvalidTools);
            }
            catch (Exception) { throw new InvalidOperationException(InvalidTools); }
        }

        private static string ImportArchive(Stream input, string expectedDigest)
        {
            if (input.Length == 0 || input.Length > ArchiveLimit)
                throw new InvalidOperationException(InvalidArchive);
            string id = Digest(input);
            if (expectedDigest != null && id != expectedDigest)
                throw new InvalidOperationException(InvalidArchive);
            input.Position = 0;
            using (var zip = new ZipArchive(input, ZipArchiveMode.Read))
                return Import(Entries(zip), id);
        }

        internal static string Select(string file)
        {
            try
            {
                string path = Absolute(file);
                if (String.Equals(Path.GetFileName(path), Files[0], StringComparison.OrdinalIgnoreCase))
                {
                    if (Trusted(path)) return path;
                    throw new InvalidOperationException(InvalidTools);
                }
                if (!String.Equals(Path.GetExtension(path), ".zip", StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException(I18n.T("اختر ملف adb.exe أو حزمة Platform Tools بصيغة ZIP."));
                if (!SafeParents(Path.GetDirectoryName(path)) || !RegularFile(path))
                    throw new InvalidOperationException(InvalidArchive);
                using (FileStream input = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.Read))
                    return ImportArchive(input, null);
            }
            catch (InvalidOperationException) { throw; }
            catch (Exception e)
            {
                throw new InvalidOperationException(I18n.T("تعذّر فتح الأدوات. اختر ملفًا محليًا سليمًا من Google."), e);
            }
        }

        // Never resolve a drive-relative path, a UNC share, a device path or an alternate data stream.
        private static string Absolute(string path)
        {
            if (String.IsNullOrEmpty(path) || path.Length < 3 || path[1] != ':' ||
                (path[2] != '\\' && path[2] != '/') || path.IndexOf(':', 2) >= 0)
                throw new InvalidOperationException(I18n.T("اختر ملفًا على قرص محلي."));
            string full = Path.GetFullPath(path);
            DriveType type = new DriveInfo(Path.GetPathRoot(full)).DriveType;
            if (type != DriveType.Fixed && type != DriveType.Removable)
                throw new InvalidOperationException(I18n.T("اختر ملفًا على قرص محلي."));
            return full;
        }

        private static bool SafeParents(string path)
        {
            for (DirectoryInfo d = new DirectoryInfo(path); d != null; d = d.Parent)
                if (!d.Exists || (d.Attributes & FileAttributes.ReparsePoint) != 0) return false;
            return true;
        }

        private static bool RegularFile(string path)
        {
            return File.Exists(path) &&
                (File.GetAttributes(path) & (FileAttributes.Directory | FileAttributes.ReparsePoint)) == 0;
        }

        private static bool SafeFolder(string folder)
        {
            if (!SafeParents(folder)) return false;
            var components = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
            foreach (string path in Directory.EnumerateFileSystemEntries(folder))
            {
                string name = Path.GetFileName(path).TrimEnd(' ', '.');
                if (Array.Exists(Files, file => file.Equals(name, StringComparison.OrdinalIgnoreCase)))
                {
                    if (components.ContainsKey(name)) return false;
                    components.Add(name, true);
                    continue;
                }
                // Exclude DLL side-loading and local DLL/assembly redirection alongside adb.exe.
                if (name.EndsWith(".dll", StringComparison.OrdinalIgnoreCase) ||
                    name.Equals("adb.exe.local", StringComparison.OrdinalIgnoreCase) ||
                    name.Equals("adb.exe.manifest", StringComparison.OrdinalIgnoreCase)) return false;
            }
            return components.Count == Files.Length;
        }

        private static bool ValidSize(int index, long size)
        {
            return size > 0 && size <= (index == 0 ? 32L : 4L) * MiB;
        }

        private static string Digest(Stream input)
        {
            using (SHA256 sha = SHA256.Create())
                return BitConverter.ToString(sha.ComputeHash(input)).Replace("-", "");
        }

        internal static bool Trusted(string adbPath)
        {
            FileStream[] streams = new FileStream[Files.Length];
            try
            {
                string path = Absolute(adbPath);
                if (!String.Equals(Path.GetFileName(path), Files[0], StringComparison.OrdinalIgnoreCase)) return false;
                string folder = Path.GetDirectoryName(path);
                if (!SafeFolder(folder)) return false;
                // Keep all three handles open without write/delete sharing through the whole check.
                for (int i = 0; i < Files.Length; ++i)
                {
                    string file = i == 0 ? path : Path.Combine(folder, Files[i]);
                    if (!RegularFile(file)) return false;
                    streams[i] = File.Open(file, FileMode.Open, FileAccess.Read, FileShare.Read);
                    if (!ValidSize(i, streams[i].Length)) return false;
                }
                for (int i = 0; i < streams.Length; ++i)
                {
                    FileStream stream = streams[i];
                    if (Digest(stream) == Known[i]) continue;
                    stream.Position = 0;
                    if (!GoogleSignature(stream) || !CorrectComponent(stream, i)) return false;
                }
                return SafeFolder(folder);
            }
            catch (Exception) { return false; }
            finally
            {
                foreach (FileStream stream in streams) if (stream != null) stream.Dispose();
            }
        }

        // A different Google-signed program renamed to adb.exe is not a platform tool.
        private static bool CorrectComponent(FileStream file, int index)
        {
            string original = FileVersionInfo.GetVersionInfo(file.Name).OriginalFilename;
            if (!String.IsNullOrEmpty(original))
                return String.Equals(original, Files[index], StringComparison.OrdinalIgnoreCase);
            if (index != 0) return false;
            // Google's Windows adb currently has no VERSIONINFO resource.
            const string banner = "Android Debug Bridge version";
            file.Position = 0;
            byte[] buffer = new byte[65536];
            int keep = 0, count;
            while ((count = file.Read(buffer, keep, buffer.Length - keep)) > 0)
            {
                int length = keep + count;
                if (Encoding.ASCII.GetString(buffer, 0, length).Contains(banner)) return true;
                keep = Math.Min(length, banner.Length - 1);
                Buffer.BlockCopy(buffer, length - keep, buffer, 0, keep);
            }
            return false;
        }

        private static ZipArchiveEntry[] Entries(ZipArchive zip)
        {
            if (zip.Entries.Count > 1024) throw new InvalidOperationException(InvalidArchive);
            var names = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
            ZipArchiveEntry[] result = new ZipArchiveEntry[Files.Length];
            foreach (ZipArchiveEntry entry in zip.Entries)
            {
                string name = entry.FullName;
                int kind = (entry.ExternalAttributes >> 16) & 0xf000;
                bool folder = name.EndsWith("/", StringComparison.Ordinal);
                if (name.Length > 512 || !name.StartsWith("platform-tools/", StringComparison.Ordinal) ||
                    (entry.ExternalAttributes & (int)FileAttributes.ReparsePoint) != 0 ||
                    (kind != 0 && kind != (folder ? 0x4000 : 0x8000)))
                    throw new InvalidOperationException(InvalidArchive);
                if (folder) name = name.Substring(0, name.Length - 1);
                foreach (string part in name.Split('/'))
                    if (part.Length == 0 || part.EndsWith(".", StringComparison.Ordinal) ||
                        part.EndsWith(" ", StringComparison.Ordinal) || part.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0)
                        throw new InvalidOperationException(InvalidArchive);
                if (names.ContainsKey(name)) throw new InvalidOperationException(InvalidArchive);
                names.Add(name, true);
                if (folder) continue;
                for (int i = 0; i < Files.Length; ++i)
                {
                    if (!name.Equals("platform-tools/" + Files[i], StringComparison.OrdinalIgnoreCase)) continue;
                    if (!ValidSize(i, entry.Length) || entry.CompressedLength <= 0)
                        throw new InvalidOperationException(InvalidArchive);
                    result[i] = entry;
                }
            }
            if (Array.Exists(result, item => item == null)) throw new InvalidOperationException(InvalidArchive);
            return result;
        }

        private static string Import(ZipArchiveEntry[] entries, string id)
        {
            string root = Imports;
            string parent = Path.GetDirectoryName(root);
            if (!SafeParents(Local)) throw new InvalidOperationException(InvalidTools);
            Directory.CreateDirectory(parent);
            if (!SafeParents(parent)) throw new InvalidOperationException(InvalidTools);
            Directory.CreateDirectory(root);
            if (!SafeParents(root)) throw new InvalidOperationException(InvalidTools);
            string target = Path.Combine(root, id);
            string result = Path.Combine(target, Files[0]);
            if (Directory.Exists(target))
            {
                if (Trusted(result)) return result;
                throw new InvalidOperationException(I18n.T("مجلد الأدوات المحفوظة غير آمن. اختر نسخة أخرى من Google."));
            }

            // Never extract a path from the archive. Publish the three verified files together.
            string stage = Path.Combine(root, Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(stage);
            if (!SafeParents(stage)) throw new InvalidOperationException(InvalidTools);
            int created = 0;
            bool published = false;
            try
            {
                byte[] buffer = new byte[65536];
                for (int i = 0; i < entries.Length; ++i)
                {
                    string output = Path.Combine(stage, Files[i]);
                    using (Stream source = entries[i].Open())
                    using (FileStream dest = File.Open(output, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                    {
                        ++created;
                        long left = entries[i].Length;
                        while (left > 0)
                        {
                            int read = source.Read(buffer, 0, (int)Math.Min(left, buffer.Length));
                            if (read == 0) throw new InvalidOperationException(InvalidArchive);
                            dest.Write(buffer, 0, read);
                            left -= read;
                        }
                        if (source.ReadByte() != -1) throw new InvalidOperationException(InvalidArchive);
                    }
                }
                if (!Trusted(Path.Combine(stage, Files[0]))) throw new InvalidOperationException(InvalidTools);
                Directory.Move(stage, target);
                published = true;
                if (!Trusted(result)) throw new InvalidOperationException(InvalidTools);
                return result;
            }
            finally
            {
                if (!published) Discard(stage, created);
            }
        }

        private static void Discard(string stage, int created)
        {
            try
            {
                if (!SafeParents(stage)) return;
                for (int i = 0; i < created; ++i) File.Delete(Path.Combine(stage, Files[i]));
                Directory.Delete(stage, false);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct TrustFile
        {
            internal uint Size;
            internal IntPtr Path, Handle, KnownSubject;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct TrustData
        {
            internal uint Size;
            internal IntPtr PolicyCallback, SipClient;
            internal uint UiChoice, Revocation, UnionChoice;
            internal IntPtr File;
            internal uint StateAction;
            internal IntPtr State, Url;
            internal uint Flags, UiContext;
            internal IntPtr SignatureSettings;
        }

        [DllImport("wintrust.dll", ExactSpelling = true)]
        [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        private static extern int WinVerifyTrust(IntPtr window, ref Guid action, ref TrustData data);

        [DllImport("wintrust.dll", ExactSpelling = true)]
        [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        private static extern IntPtr WTHelperProvDataFromStateData(IntPtr state);

        [DllImport("wintrust.dll", ExactSpelling = true)]
        [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        private static extern IntPtr WTHelperGetProvSignerFromChain(IntPtr data, uint index, int counterSigner, uint counterIndex);

        [DllImport("wintrust.dll", ExactSpelling = true)]
        [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        private static extern IntPtr WTHelperGetProvCertFromChain(IntPtr signer, uint index);

        [DllImport("crypt32.dll", ExactSpelling = true, CharSet = CharSet.Unicode)]
        [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        private static extern uint CertGetNameStringW(IntPtr certificate, uint type, uint flags,
            [MarshalAs(UnmanagedType.LPStr)] string attribute, StringBuilder text, uint length);

        private static bool GoogleAttribute(IntPtr certificate, string oid)
        {
            var value = new StringBuilder(128);
            // CERT_NAME_ATTR_TYPE with a subject attribute OID.
            return CertGetNameStringW(certificate, 3, 0, oid, value, (uint)value.Capacity) == 11 &&
                value.ToString() == "Google LLC";
        }

        private static bool GoogleSignature(FileStream file)
        {
            Guid action = new Guid("00AAC56B-CD44-11d0-8CC2-00C04FC295EE"); // WINTRUST_ACTION_GENERIC_VERIFY_V2
            IntPtr silent = new IntPtr(-1);
            var info = new TrustFile { Size = (uint)Marshal.SizeOf(typeof(TrustFile)),
                Handle = file.SafeFileHandle.DangerousGetHandle() };
            var data = new TrustData { Size = (uint)Marshal.SizeOf(typeof(TrustData)),
                UiChoice = 2, Revocation = 1, UnionChoice = 1, StateAction = 1,
                Flags = 0x80 | 0x1000 | 0x2000 }; // Chain excluding root, cache only, no MD2/MD4.
            try
            {
                info.Path = Marshal.StringToCoTaskMemUni(file.Name);
                data.File = Marshal.AllocHGlobal((int)info.Size);
                Marshal.StructureToPtr(info, data.File, false);
                try
                {
                    if (WinVerifyTrust(silent, ref action, ref data) != 0 || data.State == IntPtr.Zero) return false;
                    // Read the leaf from the chain WinVerifyTrust actually accepted, never a second file parse.
                    IntPtr provider = WTHelperProvDataFromStateData(data.State);
                    if (provider == IntPtr.Zero) return false;
                    IntPtr signer = WTHelperGetProvSignerFromChain(provider, 0, 0, 0);
                    if (signer == IntPtr.Zero) return false;
                    IntPtr cert = WTHelperGetProvCertFromChain(signer, 0);
                    // CRYPT_PROVIDER_CERT starts with DWORD cbStruct and aligned PCCERT_CONTEXT pCert.
                    if (cert == IntPtr.Zero || Marshal.ReadInt32(cert) < 2 * IntPtr.Size) return false;
                    IntPtr context = Marshal.ReadIntPtr(cert, IntPtr.Size);
                    return context != IntPtr.Zero && GoogleAttribute(context, "2.5.4.3") &&
                        GoogleAttribute(context, "2.5.4.10");
                }
                finally
                {
                    data.StateAction = 2; // WTD_STATEACTION_CLOSE
                    WinVerifyTrust(silent, ref action, ref data);
                }
            }
            finally
            {
                Marshal.FreeHGlobal(data.File);
                Marshal.FreeCoTaskMem(info.Path);
                GC.KeepAlive(file);
            }
        }
    }
}
