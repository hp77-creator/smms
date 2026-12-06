# Keep Android manifest-declared components and ViewModels intact under R8
-keep class * extends androidx.lifecycle.AndroidViewModel {
    <init>(android.app.Application);
}
-keep class com.example.androidsmsapp.SmsReceiver
-keep class com.example.androidsmsapp.MmsReceiver
-keep class com.example.androidsmsapp.HeadlessSmsSendService
-keep class com.example.androidsmsapp.NotificationActionReceiver
