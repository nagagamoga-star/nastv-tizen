# NasTV release shrink. Media3 and Cast look a few classes up by name.
# The libraries ship their own consumer rules; these cover the app entry points.

-keep class androidx.media3.cast.DefaultCastOptionsProvider { *; }
-keep class au.nastv.app.CastSessionService { *; }
-keep class au.nastv.app.CastNotice { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Play services is optional. Phones without it hide the Cast button.
-dontwarn com.google.android.gms.**
-dontwarn com.google.common.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
