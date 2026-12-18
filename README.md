# Nexus Sessions: setup (3 edits in your NewBlackbox fork)

All edits can be made in the GitHub web editor on your phone.

## 1. Add the file
Create this file in your fork and paste in the contents of `Nexus.kt`:

    app/src/main/java/top/niunaijun/blackboxa/nexus/Nexus.kt

## 2. Add the Shizuku library
Open `app/build.gradle` and add these two lines inside `dependencies { ... }`:

    implementation 'dev.rikka.shizuku:api:13.1.5'
    implementation 'dev.rikka.shizuku:provider:13.1.5'

If the file is `build.gradle.kts`, use:

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

## 3. Edit the manifest
Open `app/src/main/AndroidManifest.xml`.

Add next to the other `<uses-permission>` lines (above `<application>`):

    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES"/>
    <uses-permission android:name="moe.shizuku.manager.permission.API_V23"/>

Add inside `<application> ... </application>`:

    <activity
        android:name="top.niunaijun.blackboxa.nexus.NexusActivity"
        android:label="Nexus Sessions"
        android:exported="true"
        android:configChanges="orientation|screenSize|keyboardHidden|smallestScreenSize|screenLayout|density"
        android:theme="@android:style/Theme.Material.NoActionBar">
        <intent-filter>
            <action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LAUNCHER"/>
        </intent-filter>
    </activity>

    <provider
        android:name="rikka.shizuku.ShizukuProvider"
        android:authorities="${applicationId}.shizuku"
        android:multiprocess="false"
        android:enabled="true"
        android:exported="true"
        android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"/>

Leave the original BlackBox launcher alone. You will simply get two icons.

## 4. Build and run
1. Commit the changes. Open the **Actions** tab and run the repo's build workflow.
2. Download the debug APK from the finished run and install it.
3. Open **Nexus Sessions**. Start Shizuku: the Dashboard turns green by itself. Tap **Allow** when Shizuku asks.
4. Dashboard, then **Add session**:
   - **Engine clone of an installed app**: makes a separate copy inside the engine.
   - **Installed app / clone APK (live view)**: a real package. Turn **Live view** ON and its card shows its screen.
   - **Auto-detect Roblox apps**: adds every installed Roblox app it finds.

## If the build fails
Open the failed run, copy the red error lines, and send them to me. The About tab also shows a log of every Shizuku command and engine call, which helps me fix runtime problems.
