# The receiver finds the app's host by the class name in the manifest and creates it by reflection.
-keep class * extends dev.shinyaigeek.openui.notification.OpenUINotificationHost { <init>(); }
