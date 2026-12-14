# kotlinx.serialization brings its own rules; the API models are reached only through them.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

# ks-utility file-engine reads DOCX and XLSX with StAX (javax.xml.stream), which Android lacks. The app
# checks for it at run time (documentReaderHasOffice) and sends those files to the system's viewer instead.
-dontwarn javax.xml.stream.**
