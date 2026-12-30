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
                "يتطلب معرض الصور Microsoft WebView2. هل تفتح مُثبّت Microsoft لتنزيله عبر الإنترنت؟ أعد البحث بعد التثبيت.",
                "تحديث فلتر المواقع",
                "سيحدّث سِتر خدمة الفحص الثلاثي المثبّتة ويعيد تشغيلها. قد يتوقف التصفّح للحظات. ستبقى إعدادات DNS واستثناءاته كما هي، وستواصل الخدمة إرسال أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family.",
                "هاتفك متصل",
                "عرض المستخدمين",
                "إقران الهاتف بالحاسوب",
                "حجب المواقع فقط",
                "إذا تعذّر الاتصال بـ CleanBrowsing، يجيب AdGuard Family مؤقتًا.",
                "خدمة DNS تعمل",
                "تشغيل الخدمة لا يؤكد استجابة المزوّدين الثلاثة. يختبر سِتر الحجب والبحث الآمن.",
                "تم إعداد خدمة DNS. تعذّر إكمال إعداد المتصفّحات."
            } },
            { "en", new [] {
                "Sitr will download and verify the connection tools from Google, then resume setup. By selecting “Accept and download” you agree to the Android SDK terms.",
                "Read Google’s terms",
                "Accept and download",
                "Already have the tools?",
                "Could not download or verify the Google tools. Check your connection or choose the official file manually.",
                "The gallery needs Microsoft WebView2. Open the Microsoft installer to download it online? Search again after installation.",
                "Update site filter",
                "Sitr will update and restart the installed three-provider filter service. Browsing may pause briefly. Your DNS settings and exceptions will stay the same. The service will continue sending domain names over encrypted connections to CleanBrowsing, Cloudflare Family and AdGuard Family.",
                "Phone connected",
                "View users",
                "Pair phone with this PC",
                "Site blocking only",
                "If CleanBrowsing is unreachable, AdGuard Family provides DNS answers temporarily.",
                "DNS service running",
                "A running service does not confirm that all three providers responded. Sitr tests blocking and SafeSearch.",
                "The DNS service is set up. Browser setup is incomplete."
            } },
            { "es", new [] {
                "Sitr descarga y verifica las herramientas de Google y continúa la configuración. Al aceptar la descarga, aceptas las condiciones del SDK de Android.",
                "Condiciones de Google",
                "Aceptar y descargar",
                "¿Ya tienes las herramientas?",
                "No se pudieron descargar o verificar las herramientas de Google. Comprueba la conexión o selecciona el archivo oficial.",
                "La galería necesita Microsoft WebView2. ¿Abrir el instalador de Microsoft para descargarlo? Repite la búsqueda tras instalarlo.",
                "Actualizar filtro web",
                "Sitr actualizará y reiniciará el servicio de filtrado de tres proveedores ya instalado. La navegación podría interrumpirse unos instantes. Se conservarán los ajustes y las excepciones de DNS. El servicio seguirá enviando los nombres de dominio por conexiones cifradas a CleanBrowsing, Cloudflare Family y AdGuard Family.",
                "Teléfono conectado",
                "Ver usuarios",
                "Vincular teléfono y PC",
                "Solo bloqueo de sitios",
                "Si no hay conexión con CleanBrowsing, AdGuard Family responde temporalmente a las consultas DNS.",
                "Servicio DNS en ejecución",
                "Que el servicio esté activo no confirma que los tres proveedores hayan respondido. Sitr comprueba el bloqueo y la búsqueda segura.",
                "Se configuró el servicio DNS. No se pudo completar la configuración de los navegadores."
            } },
            { "fr", new [] {
                "Sitr télécharge et vérifie les outils de Google, puis reprend la configuration. En acceptant le téléchargement, vous acceptez les conditions du SDK Android.",
                "Conditions de Google",
                "Accepter et télécharger",
                "Outils déjà disponibles ?",
                "Échec du téléchargement ou de la vérification. Vérifiez votre connexion ou sélectionnez le fichier officiel de Google.",
                "La galerie nécessite Microsoft WebView2. Ouvrir le programme d’installation de Microsoft pour le télécharger ? Relancez la recherche après l’installation.",
                "Mettre à jour le filtre web",
                "Sitr mettra à jour et redémarrera le service de filtrage à trois fournisseurs déjà installé. La navigation peut s’interrompre brièvement. Vos paramètres et exceptions DNS resteront inchangés. Le service continuera à transmettre les noms de domaine à CleanBrowsing, Cloudflare Family et AdGuard Family via des connexions chiffrées.",
                "Téléphone connecté",
                "Voir les utilisateurs",
                "Associer le téléphone au PC",
                "Sites bloqués uniquement",
                "Si CleanBrowsing est inaccessible, AdGuard Family répond temporairement aux requêtes DNS.",
                "Service DNS en cours",
                "Le fonctionnement du service ne confirme pas que les trois fournisseurs ont répondu. Sitr teste le blocage et la recherche sécurisée.",
                "Le service DNS est configuré. La configuration des navigateurs reste incomplète."
            } },
            { "pt-BR", new [] {
                "O Sitr baixa e verifica as ferramentas do Google e continua a configuração. Ao aceitar o download, você concorda com os termos do SDK do Android.",
                "Termos do Google",
                "Aceitar e baixar",
                "Já tem as ferramentas?",
                "Falha ao baixar ou verificar as ferramentas do Google. Verifique a conexão ou selecione o arquivo oficial.",
                "A galeria requer o Microsoft WebView2. Abrir o instalador da Microsoft para baixá-lo pela internet? Repita a pesquisa após a instalação.",
                "Atualizar filtro de sites",
                "O Sitr vai atualizar e reiniciar o serviço de filtragem de três provedores já instalado. A navegação pode parar por alguns instantes. As configurações e exceções de DNS serão mantidas. O serviço continuará enviando os nomes de domínio por conexões criptografadas para CleanBrowsing, Cloudflare Family e AdGuard Family.",
                "Celular conectado",
                "Ver usuários",
                "Parear o celular com o PC",
                "Apenas bloqueio de sites",
                "Se não houver conexão com o CleanBrowsing, o AdGuard Family responderá temporariamente às consultas DNS.",
                "Serviço DNS em execução",
                "O serviço em execução não confirma que os três provedores responderam. O Sitr testa o bloqueio e a pesquisa segura.",
                "O serviço DNS foi configurado. Não foi possível concluir a configuração dos navegadores."
            } },
            { "de", new [] {
                "Sitr lädt die Google-Tools herunter, prüft sie und setzt die Einrichtung fort. Mit dem Download akzeptieren Sie die Bedingungen des Android SDK.",
                "Bedingungen von Google",
                "Zustimmen und laden",
                "Tools schon vorhanden?",
                "Google-Tools konnten nicht geladen oder geprüft werden. Prüfen Sie die Verbindung oder wählen Sie die offizielle Datei aus.",
                "Die Galerie benötigt Microsoft WebView2. Microsoft-Installer zum Herunterladen öffnen? Wiederholen Sie die Suche nach der Installation.",
                "Webfilter aktualisieren",
                "Sitr aktualisiert den installierten Filterdienst mit drei Anbietern und startet ihn neu. Das Surfen kann kurz unterbrochen sein. Ihre DNS-Einstellungen und Ausnahmen bleiben erhalten. Der Dienst übermittelt Domainnamen weiterhin verschlüsselt an CleanBrowsing, Cloudflare Family und AdGuard Family.",
                "Telefon verbunden",
                "Nutzer anzeigen",
                "Telefon mit dem PC koppeln",
                "Nur Websites blockiert",
                "Wenn CleanBrowsing nicht erreichbar ist, beantwortet AdGuard Family vorübergehend die DNS-Anfragen.",
                "DNS-Dienst läuft",
                "Ein laufender Dienst bestätigt nicht, dass alle drei Anbieter geantwortet haben. Sitr prüft die Sperren und SafeSearch.",
                "Der DNS-Dienst ist eingerichtet. Die Browsereinrichtung ist unvollständig."
            } },
            { "tr", new [] {
                "Sitr, Google araçlarını indirip doğrular ve kuruluma devam eder. İndirmeyi onayladığınızda Android SDK şartlarını kabul edersiniz.",
                "Google şartlarını oku",
                "Kabul et ve indir",
                "Araçlar zaten var mı?",
                "Google araçları indirilemedi veya doğrulanamadı. Bağlantıyı kontrol edin veya resmî dosyayı seçin.",
                "Galeri için Microsoft WebView2 gerekiyor. İnternetten indirmek için Microsoft yükleyicisi açılsın mı? Yükleme bitince aramayı tekrarlayın.",
                "Site filtresini güncelle",
                "Sitr, yüklü olan üç sağlayıcılı filtre hizmetini güncelleyip yeniden başlatacak. Web’de gezinirken kısa bir kesinti olabilir. DNS ayarları ve istisnaları korunacak. Hizmet, alan adlarını CleanBrowsing, Cloudflare Family ve AdGuard Family’ye şifreli bağlantılar üzerinden göndermeye devam edecek.",
                "Telefon bağlı",
                "Kullanıcıları gör",
                "Telefonu bilgisayarla eşleştir",
                "Sadece site engelleme",
                "CleanBrowsing’e ulaşılamazsa DNS sorgularını geçici olarak AdGuard Family yanıtlar.",
                "DNS hizmeti çalışıyor",
                "Hizmetin çalışması üç sağlayıcının da yanıt verdiğini doğrulamaz. Sitr engellemeyi ve Güvenli Arama’yı sınar.",
                "DNS hizmeti yapılandırıldı. Tarayıcı kurulumu tamamlanamadı."
            } },
            { "id", new [] {
                "Sitr mengunduh dan memverifikasi alat dari Google, lalu melanjutkan penyiapan. Dengan menyetujui unduhan, Anda menerima persyaratan Android SDK.",
                "Baca persyaratan Google",
                "Setuju dan unduh",
                "Sudah punya alatnya?",
                "Alat Google gagal diunduh atau diverifikasi. Periksa koneksi atau pilih berkas resmi secara manual.",
                "Galeri memerlukan Microsoft WebView2. Buka penginstal Microsoft untuk mengunduhnya? Ulangi pencarian setelah instalasi.",
                "Perbarui filter situs",
                "Sitr akan memperbarui dan memulai ulang layanan filter tiga penyedia yang sudah terpasang. Penjelajahan web mungkin terhenti sesaat. Setelan dan pengecualian DNS tetap sama. Layanan akan terus mengirim nama domain melalui koneksi terenkripsi ke CleanBrowsing, Cloudflare Family, dan AdGuard Family.",
                "Ponsel terhubung",
                "Lihat pengguna",
                "Sandingkan ponsel dengan PC",
                "Hanya pemblokiran situs",
                "Jika CleanBrowsing tidak dapat dihubungi, AdGuard Family menjawab kueri DNS untuk sementara.",
                "Layanan DNS berjalan",
                "Layanan yang berjalan belum memastikan ketiga penyedia merespons. Sitr menguji pemblokiran dan SafeSearch.",
                "Layanan DNS telah disiapkan. Penyiapan browser belum selesai."
            } },
            { "hi", new [] {
                "Sitr, Google से कनेक्शन टूल डाउनलोड कर उनकी जाँच करेगा और सेटअप जारी रखेगा। डाउनलोड की सहमति देकर आप Android SDK की शर्तें स्वीकार करते हैं।",
                "Google की शर्तें पढ़ें",
                "स्वीकार करके डाउनलोड करें",
                "टूल पहले से हैं?",
                "Google टूल डाउनलोड नहीं हुए या जाँच असफल रही। इंटरनेट जाँचें या आधिकारिक फ़ाइल चुनें।",
                "गैलरी के लिए Microsoft WebView2 चाहिए। इसे डाउनलोड करने के लिए Microsoft का इंस्टॉलर खोलें? इंस्टॉल होने के बाद फिर खोजें।",
                "साइट फ़िल्टर अपडेट करें",
                "Sitr तीन प्रदाताओं वाली मौजूदा फ़िल्टर सेवा को अपडेट करके फिर से शुरू करेगा। ब्राउज़िंग कुछ पल के लिए रुक सकती है। DNS सेटिंग और अपवाद जस के तस रहेंगे। सेवा एन्क्रिप्ट किए गए कनेक्शन से CleanBrowsing, Cloudflare Family और AdGuard Family को डोमेन नाम भेजती रहेगी।",
                "फ़ोन जुड़ गया",
                "उपयोगकर्ता देखें",
                "फ़ोन को कंप्यूटर से जोड़ें",
                "केवल वेबसाइट रोकना चालू है",
                "CleanBrowsing से कनेक्शन न होने पर AdGuard Family कुछ समय के लिए DNS अनुरोधों का जवाब देता है।",
                "DNS सेवा चालू है",
                "सेवा चालू होने से तीनों प्रदाताओं के जवाब की पुष्टि नहीं होती। Sitr साइट ब्लॉक करने और सुरक्षित खोज की जाँच करता है।",
                "DNS सेवा सेट हो गई है। ब्राउज़र का सेटअप पूरा नहीं हुआ।"
            } },
            { "ur", new [] {
                "Sitr گوگل سے رابطے کے ٹولز ڈاؤن لوڈ کر کے ان کی تصدیق کرے گا اور سیٹ اپ جاری رکھے گا۔ ڈاؤن لوڈ پر رضامندی سے آپ Android SDK کی شرائط قبول کرتے ہیں۔",
                "گوگل کی شرائط پڑھیں",
                "قبول اور ڈاؤن لوڈ کریں",
                "ٹولز پہلے سے موجود ہیں؟",
                "گوگل ٹولز ڈاؤن لوڈ یا تصدیق نہیں ہو سکے۔ انٹرنیٹ چیک کریں یا آفیشل فائل منتخب کریں۔",
                "گیلری کے لیے Microsoft WebView2 ضروری ہے۔ ڈاؤن لوڈ کے لیے Microsoft کا انسٹالر کھولیں؟ تنصیب کے بعد دوبارہ تلاش کریں۔",
                "سائٹ فلٹر اپ ڈیٹ کریں",
                "Sitr تین فراہم کنندگان والی موجودہ فلٹر سروس کو اپ ڈیٹ کر کے دوبارہ شروع کرے گا۔ براؤزنگ چند لمحوں کے لیے رک سکتی ہے۔ DNS کی ترتیبات اور استثنا برقرار رہیں گے۔ سروس ڈومین کے نام خفیہ رابطوں کے ذریعے CleanBrowsing، Cloudflare Family اور AdGuard Family کو بھیجتی رہے گی۔",
                "فون منسلک ہے",
                "صارفین دیکھیں",
                "فون کو کمپیوٹر سے جوڑیں",
                "صرف ویب سائٹس کی روک تھام فعال ہے",
                "اگر CleanBrowsing سے رابطہ نہ ہو سکے تو AdGuard Family عارضی طور پر DNS درخواستوں کا جواب دیتا ہے۔",
                "DNS سروس چل رہی ہے",
                "سروس چلنے سے یہ تصدیق نہیں ہوتی کہ تینوں فراہم کنندگان نے جواب دیا ہے۔ Sitr ویب سائٹس کی روک تھام اور محفوظ تلاش کی جانچ کرتا ہے۔",
                "DNS سروس کی ترتیب مکمل ہو گئی۔ براؤزرز کی ترتیب مکمل نہیں ہو سکی۔"
            } },
            { "zh-Hans", new [] {
                "Sitr 将从 Google 下载连接工具，验证后继续设置。选择“同意并下载”即表示接受 Android SDK 条款。",
                "阅读 Google 条款",
                "同意并下载",
                "已有工具？",
                "无法下载或验证 Google 工具。请检查网络连接或手动选择官方文件。",
                "图库需要 Microsoft WebView2。是否打开 Microsoft 安装程序进行在线下载？安装完成后请重新搜索。",
                "更新网站过滤器",
                "Sitr 将更新并重启已安装的三方联合过滤服务，浏览网页时可能会短暂中断。DNS 设置和例外规则将保持不变。服务将继续通过加密连接向 CleanBrowsing、Cloudflare Family 和 AdGuard Family 发送域名。",
                "手机已连接",
                "查看用户",
                "将手机与电脑配对",
                "仅开启了网站拦截",
                "无法连接 CleanBrowsing 时，AdGuard Family 将临时响应 DNS 查询。",
                "DNS 服务正在运行",
                "服务运行中并不代表三家提供商均已响应。Sitr 会测试网站拦截和安全搜索。",
                "DNS 服务已设置，浏览器设置未完成。"
            } }
        };

        internal static string ToolsInfo { get { return Labels[I18n.Tag][0]; } }
        internal static string Terms { get { return Labels[I18n.Tag][1]; } }
        internal static string Accept { get { return Labels[I18n.Tag][2]; } }
        internal static string Manual { get { return Labels[I18n.Tag][3]; } }
        internal static string DownloadError { get { return Labels[I18n.Tag][4]; } }
        internal static string WebSetup { get { return Labels[I18n.Tag][5]; } }
        internal static string UpdateSites { get { return Labels[I18n.Tag][6]; } }
        internal static string UpdateSitesInfo { get { return Labels[I18n.Tag][7]+" "+ResolverFallback; } }
        internal static string PhoneConnected { get { return Labels[I18n.Tag][8]; } }
        internal static string OpenUsers { get { return Labels[I18n.Tag][9]; } }
        internal static string PairPhone { get { return Labels[I18n.Tag][10]; } }
        internal static string SitesOnly { get { return Labels[I18n.Tag][11]; } }
        internal static string ResolverFallback { get { return Labels[I18n.Tag][12]; } }
        internal static string ResolverRunning { get { return Labels[I18n.Tag][13]; } }
        internal static string ResolverHint { get { return Labels[I18n.Tag][14]; } }
        internal static string BrowserIncomplete { get { return Labels[I18n.Tag][15]; } }
    }
}
