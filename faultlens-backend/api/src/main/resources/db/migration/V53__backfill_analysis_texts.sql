-- Rule engine texts written by earlier versions (V52): correct Turkish letters and add English. Only
-- rows of the rule engine whose text is exactly one of its own are touched; AI answers and any other
-- text stay as they are. Row locks only, on rows the application never updates; can be repeated.
UPDATE analyses AS a
SET root_cause = t.tr, root_cause_en = t.en
FROM (VALUES
    ('Null referans erisimi. Nesne initialize edilmemis veya beklenmedik null deger dondurulmus.',
     'Null referans erişimi. Nesne initialize edilmemiş veya beklenmedik null değer döndürülmüş.',
     'Null reference access. The object was not initialized, or an unexpected null value was returned.'),
    ('Sonsuz recursive cagri.',
     'Sonsuz recursive çağrı.',
     'Endless recursive call.'),
    ('JVM heap alani doldu.',
     'JVM heap alanı doldu.',
     'The JVM heap is full.'),
    ('Veritabani baglanti havuzu yetersiz veya DB yanit vermiyor.',
     'Veritabanı bağlantı havuzu yetersiz veya DB yanıt vermiyor.',
     'The database connection pool is too small, or the database is not responding.'),
    ('Bagimli servis veya veritabanina ulasilamiyor.',
     'Bağımlı servis veya veritabanına ulaşılamıyor.',
     'A dependent service or the database cannot be reached.'),
    ('Eksik bagimlilik veya classpath sorunu.',
     'Eksik bağımlılık veya classpath sorunu.',
     'A dependency is missing, or the classpath is wrong.'),
    ('Bilinmeyen hata',
     'Bilinmeyen hata',
     'Unknown error')
) AS t(old, tr, en)
WHERE a.engine_type = 'RULE_BASED' AND a.root_cause = t.old;

UPDATE analyses AS a
SET suggestion = t.tr, suggestion_en = t.en
FROM (VALUES
    ('Stack trace''deki tekrar eden method cagrilarini incele, base case ekle.',
     'Stack trace''deki tekrar eden method çağrılarını incele, base case ekle.',
     'Look at the repeating method calls in the stack trace and add a base case.'),
    ('JVM -Xmx parametresini artir, heap dump al ve memory leak analizi yap.',
     'JVM -Xmx parametresini artır, heap dump al ve memory leak analizi yap.',
     'Raise the JVM -Xmx setting, take a heap dump and analyze it for memory leaks.'),
    ('HikariCP pool boyutunu artir, uzun suren sorgulari ve connection leak''leri kontrol et.',
     'HikariCP pool boyutunu artır, uzun süren sorguları ve connection leak''leri kontrol et.',
     'Raise the HikariCP pool size and look for long-running queries and connection leaks.'),
    ('Network policy, servis health durumu ve firewall kurallarini kontrol et.',
     'Network policy, servis health durumu ve firewall kurallarını kontrol et.',
     'Check the network policy, the health of the service and the firewall rules.'),
    ('pom.xml / build.gradle bagimliliklarini ve deployment artifact''ini kontrol et.',
     'pom.xml / build.gradle bağımlılıklarını ve deployment artifact''ini kontrol et.',
     'Check the dependencies in pom.xml / build.gradle and the deployment artifact.'),
    ('Log detaylarini, son deployment kayitlarini ve bagimli servis durumlarini birlikte incele.',
     'Log detaylarını, son deployment kayıtlarını ve bağımlı servis durumlarını birlikte incele.',
     'Look at the log details, recent deployments and dependent services together.')
) AS t(old, tr, en)
WHERE a.engine_type = 'RULE_BASED' AND a.suggestion = t.old;

-- NullPointerRule's suggestion ends with the first application line of the trace, or says there is none.
UPDATE analyses
SET suggestion = 'Stack trace''deki ilk uygulama satırını kontrol et: '
        || CASE WHEN t.tail = 'uygulama satiri bulunamadi' THEN 'uygulama satırı bulunamadı' ELSE t.tail END,
    suggestion_en = 'Check the first application line in the stack trace: '
        || CASE WHEN t.tail = 'uygulama satiri bulunamadi' THEN 'no application line found' ELSE t.tail END
FROM (SELECT id, substr(suggestion, length('Stack trace''deki ilk uygulama satirini kontrol et: ') + 1) AS tail
        FROM analyses
       WHERE engine_type = 'RULE_BASED' AND starts_with(suggestion, 'Stack trace''deki ilk uygulama satirini kontrol et: ')) AS t
WHERE analyses.id = t.id;
