using System.Collections.Generic;

namespace Sitr.Activation
{
    // Desktop-only setup text can ship independently of the signed Android release.
    internal static class DesktopText
    {
        private static readonly Dictionary<string,string[]> Labels = new Dictionary<string,string[]> {
            { "ar", new [] {
                "ينزّل سِتر أدوات الاتصال من Google ويتحقّق منها ثم يتابع الفحص. بالضغط على «أوافق وأنزّل» تقبل شروط Android SDK.",
                "قراءة شروط Google",
                "أوافق وأنزّل",
                "لديك الأدوات بالفعل؟",
                "تعذّر تنزيل أدوات Google أو التحقّق منها. راجع الإنترنت أو اختر الملف الرسمي يدويًا.",
                "يتطلب معرض الصور Microsoft WebView2. هل تفتح مُثبّت Microsoft لتنزيله عبر الإنترنت؟ أعد البحث بعد التثبيت."
            } },
            { "en", new [] {
                "Sitr will download and verify the connection tools from Google, then resume setup. By selecting “Accept and download” you agree to the Android SDK terms.",
                "Read Google’s terms",
                "Accept and download",
                "Already have the tools?",
                "Could not download or verify the Google tools. Check your connection or choose the official file manually.",
                "The gallery needs Microsoft WebView2. Open the Microsoft installer to download it online? Search again after installation."
            } },
            { "es", new [] {
                "Sitr descarga y verifica las herramientas de Google y continúa la configuración. Al aceptar la descarga, aceptas las condiciones del SDK de Android.",
                "Condiciones de Google",
                "Aceptar y descargar",
                "¿Ya tienes las herramientas?",
                "No se pudieron descargar o verificar las herramientas de Google. Comprueba la conexión o selecciona el archivo oficial.",
                "La galería necesita Microsoft WebView2. ¿Abrir el instalador de Microsoft para descargarlo? Repite la búsqueda tras instalarlo."
            } },
            { "fr", new [] {
                "Sitr télécharge et vérifie les outils de Google, puis reprend la configuration. En acceptant le téléchargement, vous acceptez les conditions du SDK Android.",
                "Conditions de Google",
                "Accepter et télécharger",
                "Outils déjà disponibles ?",
                "Échec du téléchargement ou de la vérification. Vérifiez votre connexion ou sélectionnez le fichier officiel de Google.",
                "La galerie nécessite Microsoft WebView2. Ouvrir le programme d’installation de Microsoft pour le télécharger ? Relancez la recherche après l’installation."
            } },
            { "pt-BR", new [] {
                "O Sitr baixa e verifica as ferramentas do Google e continua a configuração. Ao aceitar o download, você concorda com os termos do SDK do Android.",
                "Termos do Google",
                "Aceitar e baixar",
                "Já tem as ferramentas?",
                "Falha ao baixar ou verificar as ferramentas do Google. Verifique a conexão ou selecione o arquivo oficial.",
                "A galeria requer o Microsoft WebView2. Abrir o instalador da Microsoft para baixá-lo pela internet? Repita a pesquisa após a instalação."
            } },
            { "de", new [] {
                "Sitr lädt die Google-Tools herunter, prüft sie und setzt die Einrichtung fort. Mit dem Download akzeptieren Sie die Bedingungen des Android SDK.",
                "Bedingungen von Google",
                "Zustimmen und laden",
                "Tools schon vorhanden?",
                "Google-Tools konnten nicht geladen oder geprüft werden. Prüfen Sie die Verbindung oder wählen Sie die offizielle Datei aus.",
                "Die Galerie benötigt Microsoft WebView2. Microsoft-Installer zum Herunterladen öffnen? Wiederholen Sie die Suche nach der Installation."
            } },
            { "tr", new [] {
                "Sitr, Google araçlarını indirip doğrular ve kuruluma devam eder. İndirmeyi onayladığınızda Android SDK şartlarını kabul edersiniz.",
                "Google şartlarını oku",
                "Kabul et ve indir",
                "Araçlar zaten var mı?",
                "Google araçları indirilemedi veya doğrulanamadı. Bağlantıyı kontrol edin veya resmî dosyayı seçin.",
                "Galeri için Microsoft WebView2 gerekiyor. İnternetten indirmek için Microsoft yükleyicisi açılsın mı? Yükleme bitince aramayı tekrarlayın."
            } },
            { "id", new [] {
                "Sitr mengunduh dan memverifikasi alat dari Google, lalu melanjutkan penyiapan. Dengan menyetujui unduhan, Anda menerima persyaratan Android SDK.",
                "Baca persyaratan Google",
                "Setuju dan unduh",
                "Sudah punya alatnya?",
                "Alat Google gagal diunduh atau diverifikasi. Periksa koneksi atau pilih berkas resmi secara manual.",
                "Galeri memerlukan Microsoft WebView2. Buka penginstal Microsoft untuk mengunduhnya? Ulangi pencarian setelah instalasi."
            } },
            { "hi", new [] {
                "Sitr, Google से कनेक्शन टूल डाउनलोड कर उनकी जाँच करेगा और सेटअप जारी रखेगा। डाउनलोड की सहमति देकर आप Android SDK की शर्तें स्वीकार करते हैं।",
                "Google की शर्तें पढ़ें",
                "स्वीकार करके डाउनलोड करें",
                "टूल पहले से हैं?",
                "Google टूल डाउनलोड नहीं हुए या जाँच असफल रही। इंटरनेट जाँचें या आधिकारिक फ़ाइल चुनें।",
                "गैलरी के लिए Microsoft WebView2 चाहिए। इसे डाउनलोड करने के लिए Microsoft का इंस्टॉलर खोलें? इंस्टॉल होने के बाद फिर खोजें।"
            } },
            { "ur", new [] {
                "Sitr گوگل سے رابطے کے ٹولز ڈاؤن لوڈ کر کے ان کی تصدیق کرے گا اور سیٹ اپ جاری رکھے گا۔ ڈاؤن لوڈ پر رضامندی سے آپ Android SDK کی شرائط قبول کرتے ہیں۔",
                "گوگل کی شرائط پڑھیں",
                "قبول اور ڈاؤن لوڈ کریں",
                "ٹولز پہلے سے موجود ہیں؟",
                "گوگل ٹولز ڈاؤن لوڈ یا تصدیق نہیں ہو سکے۔ انٹرنیٹ چیک کریں یا آفیشل فائل منتخب کریں۔",
                "گیلری کے لیے Microsoft WebView2 ضروری ہے۔ ڈاؤن لوڈ کے لیے Microsoft کا انسٹالر کھولیں؟ تنصیب کے بعد دوبارہ تلاش کریں۔"
            } },
            { "zh-Hans", new [] {
                "Sitr 将从 Google 下载连接工具，验证后继续设置。选择“同意并下载”即表示接受 Android SDK 条款。",
                "阅读 Google 条款",
                "同意并下载",
                "已有工具？",
                "无法下载或验证 Google 工具。请检查网络连接或手动选择官方文件。",
                "图库需要 Microsoft WebView2。是否打开 Microsoft 安装程序进行在线下载？安装完成后请重新搜索。"
            } }
        };

        internal static string ToolsInfo { get { return Labels[I18n.Tag][0]; } }
        internal static string Terms { get { return Labels[I18n.Tag][1]; } }
        internal static string Accept { get { return Labels[I18n.Tag][2]; } }
        internal static string Manual { get { return Labels[I18n.Tag][3]; } }
        internal static string DownloadError { get { return Labels[I18n.Tag][4]; } }
        internal static string WebSetup { get { return Labels[I18n.Tag][5]; } }
    }
}
