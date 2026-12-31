// Native macOS Now Playing / media-key bridge for BitChord Desktop.
//
// MediaPlayer's MPNowPlayingInfoCenter publishes the current track to Control Center,
// the menu bar Now Playing widget, lock screen and AirPods/headset controls. The
// MPRemoteCommandCenter handlers receive play/pause/next/previous/seek commands from
// the keyboard media keys and Control Center without Accessibility permissions.
//
// This is loaded as a JNI library by DesktopMacMedia (see native/macos-media in the
// Gradle build) and only ever compiled for macOS.

#import <Foundation/Foundation.h>
#import <AppKit/AppKit.h>
#import <MediaPlayer/MediaPlayer.h>
#import <jni.h>
#import <dispatch/dispatch.h>
#import <math.h>

static JavaVM *g_vm = NULL;
static jobject g_class = NULL;
static jmethodID g_onButton = NULL;
static jmethodID g_onSeek = NULL;
static NSMutableArray *g_targets = nil;
static BOOL g_handlersInstalled = NO;

// Button codes shared with DesktopMacMedia.kt.
static const jint BUTTON_PLAY = 0;
static const jint BUTTON_PAUSE = 1;
static const jint BUTTON_TOGGLE = 2;
static const jint BUTTON_NEXT = 3;
static const jint BUTTON_PREVIOUS = 4;
static const jint BUTTON_STOP = 5;

static void callJavaButton(jint button) {
    if (g_vm == NULL || g_class == NULL || g_onButton == NULL) return;
    JNIEnv *env = NULL;
    BOOL detach = NO;
    jint rc = (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, (void **)&env, NULL) != JNI_OK) return;
        detach = YES;
    }
    if (env != NULL) {
        (*env)->CallStaticVoidMethod(env, g_class, g_onButton, button);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (detach) (*g_vm)->DetachCurrentThread(g_vm);
}

static void callJavaSeek(jlong positionMs) {
    if (g_vm == NULL || g_class == NULL || g_onSeek == NULL) return;
    JNIEnv *env = NULL;
    BOOL detach = NO;
    jint rc = (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, (void **)&env, NULL) != JNI_OK) return;
        detach = YES;
    }
    if (env != NULL) {
        (*env)->CallStaticVoidMethod(env, g_class, g_onSeek, positionMs);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (detach) (*g_vm)->DetachCurrentThread(g_vm);
}

static NSString *copyString(JNIEnv *env, jstring value) {
    if (value == NULL) return @"";
    const char *utf = (*env)->GetStringUTFChars(env, value, NULL);
    if (utf == NULL) return @"";
    NSString *result = [NSString stringWithUTF8String:utf] ?: @"";
    (*env)->ReleaseStringUTFChars(env, value, utf);
    return result;
}

static void installHandlers(void) {
    if (g_handlersInstalled) return;
    MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
    if (g_targets == nil) g_targets = [NSMutableArray array];

    void (^add)(MPRemoteCommand *, jint) = ^(MPRemoteCommand *command, jint button) {
        command.enabled = YES;
        id token = [command addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
            (void)event;
            callJavaButton(button);
            return MPRemoteCommandHandlerStatusSuccess;
        }];
        if (token != nil) [g_targets addObject:token];
    };

    add(center.playCommand, BUTTON_PLAY);
    add(center.pauseCommand, BUTTON_PAUSE);
    add(center.togglePlayPauseCommand, BUTTON_TOGGLE);
    add(center.nextTrackCommand, BUTTON_NEXT);
    add(center.previousTrackCommand, BUTTON_PREVIOUS);
    add(center.stopCommand, BUTTON_STOP);

    MPRemoteCommand *seekCommand = center.changePlaybackPositionCommand;
    seekCommand.enabled = YES;
    id seekToken = [seekCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        if ([event isKindOfClass:[MPChangePlaybackPositionCommandEvent class]]) {
            MPChangePlaybackPositionCommandEvent *seek = (MPChangePlaybackPositionCommandEvent *)event;
            callJavaSeek((jlong)(seek.positionTime * 1000.0));
        }
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    if (seekToken != nil) [g_targets addObject:seekToken];
    g_handlersInstalled = YES;
}

static void removeHandlers(void) {
    if (!g_handlersInstalled) return;
    MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
    NSArray<MPRemoteCommand *> *commands = @[
        center.playCommand, center.pauseCommand, center.togglePlayPauseCommand,
        center.nextTrackCommand, center.previousTrackCommand, center.stopCommand,
        center.changePlaybackPositionCommand,
    ];
    for (id token in g_targets ?: @[]) {
        for (MPRemoteCommand *command in commands) [command removeTarget:token];
    }
    [g_targets removeAllObjects];
    g_handlersInstalled = NO;
}

JNIEXPORT jboolean JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeStart(JNIEnv *env, jobject thiz) {
    (void)thiz;
    if (g_vm == NULL && (*env)->GetJavaVM(env, &g_vm) != JNI_OK) return JNI_FALSE;
    if (g_class == NULL) {
        jclass local = (*env)->GetObjectClass(env, thiz);
        if (local == NULL) return JNI_FALSE;
        g_onButton = (*env)->GetStaticMethodID(env, local, "onButton", "(I)V");
        g_onSeek = (*env)->GetStaticMethodID(env, local, "onSeek", "(J)V");
        if (g_onButton == NULL || g_onSeek == NULL) {
            (*env)->ExceptionClear(env);
            (*env)->DeleteLocalRef(env, local);
            return JNI_FALSE;
        }
        g_class = (*env)->NewGlobalRef(env, local);
        (*env)->DeleteLocalRef(env, local);
    }
    dispatch_async(dispatch_get_main_queue(), ^{
        installHandlers();
    });
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeStop(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    dispatch_async(dispatch_get_main_queue(), ^{
        removeHandlers();
        MPNowPlayingInfoCenter.defaultCenter.nowPlayingInfo = nil;
        MPNowPlayingInfoCenter.defaultCenter.playbackState = MPNowPlayingPlaybackStateStopped;
    });
    if (g_class != NULL && g_vm != NULL) {
        JNIEnv *current = NULL;
        if ((*g_vm)->GetEnv(g_vm, (void **)&current, JNI_VERSION_1_6) == JNI_OK && current != NULL) {
            (*current)->DeleteGlobalRef(current, g_class);
        }
        g_class = NULL;
    }
}

JNIEXPORT void JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeUpdate(
    JNIEnv *env,
    jobject thiz,
    jstring title,
    jstring artist,
    jstring album,
    jbyteArray artwork,
    jboolean isPlaying,
    jlong positionMs,
    jlong durationMs
) {
    (void)thiz;
    NSString *titleString = copyString(env, title);
    NSString *artistString = copyString(env, artist);
    NSString *albumString = copyString(env, album);
    NSData *artworkData = nil;
    if (artwork != NULL) {
        jsize length = (*env)->GetArrayLength(env, artwork);
        if (length > 0) {
            jbyte *bytes = (*env)->GetByteArrayElements(env, artwork, NULL);
            if (bytes != NULL) {
                artworkData = [NSData dataWithBytes:bytes length:(NSUInteger)length];
                (*env)->ReleaseByteArrayElements(env, artwork, bytes, JNI_ABORT);
            }
        }
    }
    const BOOL playing = isPlaying == JNI_TRUE;
    const double position = (double)positionMs / 1000.0;
    const double duration = (double)durationMs / 1000.0;

    dispatch_async(dispatch_get_main_queue(), ^{
        MPNowPlayingInfoCenter *center = MPNowPlayingInfoCenter.defaultCenter;
        if (titleString.length == 0) {
            center.nowPlayingInfo = nil;
            center.playbackState = MPNowPlayingPlaybackStateStopped;
            return;
        }
        NSMutableDictionary<NSString *, id> *info = [NSMutableDictionary dictionary];
        info[MPMediaItemPropertyTitle] = titleString;
        info[MPMediaItemPropertyArtist] = artistString;
        if (albumString.length > 0) info[MPMediaItemPropertyAlbumTitle] = albumString;
        if (duration > 0) info[MPMediaItemPropertyPlaybackDuration] = @(duration);
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = @(position);
        info[MPNowPlayingInfoPropertyPlaybackRate] = @(playing ? 1.0 : 0.0);
        info[MPNowPlayingInfoPropertyDefaultPlaybackRate] = @1.0;
        info[MPNowPlayingInfoPropertyMediaType] = @(MPNowPlayingInfoMediaTypeAudio);
        if (artworkData.length > 0) {
            NSImage *image = [[NSImage alloc] initWithData:artworkData];
            if (image != nil && image.size.width > 0 && image.size.height > 0) {
                MPMediaItemArtwork *art = [[MPMediaItemArtwork alloc] initWithBoundsSize:image.size
                    requestHandler:^NSImage *(CGSize size) {
                        (void)size;
                        return image;
                    }];
                info[MPMediaItemPropertyArtwork] = art;
            }
        }
        center.nowPlayingInfo = info;
        center.playbackState = playing ? MPNowPlayingPlaybackStatePlaying : MPNowPlayingPlaybackStatePaused;
    });
}

JNIEXPORT void JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeSetIcon(
    JNIEnv *env,
    jobject thiz,
    jbyteArray png,
    jboolean useBundleIcon
) {
    (void)thiz;
    if (png == NULL) return;
    jsize length = (*env)->GetArrayLength(env, png);
    if (length <= 0) return;
    jbyte *bytes = (*env)->GetByteArrayElements(env, png, NULL);
    if (bytes == NULL) return;
    NSData *data = [NSData dataWithBytes:bytes length:(NSUInteger)length];
    (*env)->ReleaseByteArrayElements(env, png, bytes, JNI_ABORT);
    dispatch_async(dispatch_get_main_queue(), ^{
        NSImage *image = nil;
        if (useBundleIcon == JNI_TRUE) {
            // Use the IconServices-rendered bundle icon rather than the raw .icns. The Dock
            // renders the bundle icon through IconServices (including Liquid Glass styling),
            // so assigning the raw ICNS bypasses that styling and makes the running tile look
            // smaller/inset than the quit tile. Clearing applicationIconImage alone does not
            // refresh the Dock's cached bundle icon, so assign the workspace icon and ask the
            // Dock tile to redraw.
            NSString *bundlePath = NSBundle.mainBundle.bundlePath;
            if (bundlePath.length > 0 && [bundlePath.pathExtension caseInsensitiveCompare:@"app"] == NSOrderedSame) {
                image = [[NSWorkspace sharedWorkspace] iconForFile:bundlePath];
                if (image != nil) {
                    // iconForFile: returns a 32pt icon; AppKit snapshots applicationIconImage at
                    // its logical size, so size it up to keep the Dock tile crisp on Retina.
                    image.size = NSMakeSize(256.0, 256.0);
                } else {
                    NSString *icnsPath = [bundlePath stringByAppendingPathComponent:@"Contents/Resources/BitChord.icns"];
                    image = [[NSImage alloc] initWithContentsOfFile:icnsPath];
                }
            }
        }
        if (image == nil) image = [[NSImage alloc] initWithData:data];
        if (image == nil) return;
        NSApplication *app = NSApplication.sharedApplication;
        app.applicationIconImage = image;
        [app.dockTile display];
    });
}

// Returns [lightAccentArgb, darkAccentArgb] resolved from AppKit's controlAccentColor
// under the Aqua and Dark Aqua appearances. Null when AppKit cannot supply a colour.
JNIEXPORT jintArray JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeAccentColors(
    JNIEnv *env,
    jobject thiz
) {
    (void)thiz;
    CGFloat light[3] = {0.0, 0.0, 0.0};
    CGFloat dark[3] = {0.0, 0.0, 0.0};
    __block BOOL lightOk = NO;
    __block BOOL darkOk = NO;
    void (^readAccent)(NSAppearanceName, CGFloat *, BOOL *) = ^(NSAppearanceName name, CGFloat *out, BOOL *ok) {
        NSAppearance *appearance = [NSAppearance appearanceNamed:name];
        if (appearance == nil) return;
        [appearance performAsCurrentDrawingAppearance:^{
            NSColor *color = [NSColor controlAccentColor];
            if (color == nil) return;
            NSColor *srgb = [color colorUsingColorSpace:[NSColorSpace sRGBColorSpace]];
            if (srgb == nil) return;
            CGFloat r = srgb.redComponent;
            CGFloat g = srgb.greenComponent;
            CGFloat b = srgb.blueComponent;
            if (!isfinite(r) || !isfinite(g) || !isfinite(b)) return;
            out[0] = fmin(fmax(r, 0.0), 1.0);
            out[1] = fmin(fmax(g, 0.0), 1.0);
            out[2] = fmin(fmax(b, 0.0), 1.0);
            *ok = YES;
        }];
    };
    readAccent(NSAppearanceNameAqua, light, &lightOk);
    readAccent(NSAppearanceNameDarkAqua, dark, &darkOk);
    if (!lightOk && !darkOk) return NULL;
    if (!lightOk) { light[0] = dark[0]; light[1] = dark[1]; light[2] = dark[2]; }
    if (!darkOk) { dark[0] = light[0]; dark[1] = light[1]; dark[2] = light[2]; }
    jint packed[2];
    packed[0] = (jint)(0xFF000000u |
        ((jint)lround(light[0] * 255.0) << 16) |
        ((jint)lround(light[1] * 255.0) << 8) |
        (jint)lround(light[2] * 255.0));
    packed[1] = (jint)(0xFF000000u |
        ((jint)lround(dark[0] * 255.0) << 16) |
        ((jint)lround(dark[1] * 255.0) << 8) |
        (jint)lround(dark[2] * 255.0));
    jintArray result = (*env)->NewIntArray(env, 2);
    if (result == NULL) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, 2, packed);
    return result;
}

// Returns [flags, glassTintMilli, glassTintOverride].
// flags: 1 reduce transparency, 2 increase contrast, 4 reduce motion,
//        8 differentiate without colour.
// glassTintMilli: 0..1000 from NSGlassTintAmount, or -1 when unset.
// glassTintOverride: 1 tinted, 0 clear, -1 unset (NSGlassDiffusionSetting /
//        NSLiquidGlassSetting on macOS 26, NSGlassTintAmount on macOS 27).
JNIEXPORT jintArray JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeMacAppearance(
    JNIEnv *env,
    jobject thiz
) {
    (void)thiz;
    jint flags = 0;
    NSWorkspace *workspace = [NSWorkspace sharedWorkspace];
    if (workspace.accessibilityDisplayShouldReduceTransparency) flags |= 1;
    if (workspace.accessibilityDisplayShouldIncreaseContrast) flags |= 2;
    if (workspace.accessibilityDisplayShouldReduceMotion) flags |= 4;
    if (workspace.accessibilityDisplayShouldDifferentiateWithoutColor) flags |= 8;

    NSUserDefaults *defaults = [NSUserDefaults standardUserDefaults];
    jint tintMilli = -1;
    id tintObject = [defaults objectForKey:@"NSGlassTintAmount"];
    if (tintObject != nil) {
        double amount = [defaults doubleForKey:@"NSGlassTintAmount"];
        if (amount >= 0.0 && amount <= 1.0) {
            tintMilli = (jint)lround(amount * 1000.0);
        }
    }
    jint overrideCode = -1;
    id diffusion = [defaults objectForKey:@"NSGlassDiffusionSetting"];
    id liquid = [defaults objectForKey:@"NSLiquidGlassSetting"];
    id glassSetting = diffusion != nil ? diffusion : liquid;
    if (glassSetting != nil && [glassSetting respondsToSelector:@selector(boolValue)]) {
        overrideCode = [glassSetting boolValue] ? 1 : 0;
    }
    jint values[3] = { flags, tintMilli, overrideCode };
    jintArray result = (*env)->NewIntArray(env, 3);
    if (result == NULL) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, 3, values);
    return result;
}

// Returns the running app bundle path (NSBundle.mainBundle.bundlePath) so the icon
// preference can update BitChord.icns and re-sign the installed bundle.
JNIEXPORT jstring JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeBundlePath(
    JNIEnv *env,
    jobject thiz
) {
    (void)thiz;
    NSString *path = NSBundle.mainBundle.bundlePath;
    if (path.length == 0) return NULL;
    const char *utf = path.UTF8String;
    if (utf == NULL) return NULL;
    return (*env)->NewStringUTF(env, utf);
}

// Returns [bandHeightPx, leadingEdgeMaxXPx, centerFromTopPx] in AWT logical points.
JNIEXPORT jfloatArray JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeTitleBarMetrics(JNIEnv *env, jobject thiz) {
    (void)thiz;
    __block float band = 0.0f;
    __block float leadingEdge = 0.0f;
    __block float centerFromTop = 0.0f;
    __block BOOL found = NO;
    void (^read)(void) = ^{
        NSWindow *candidate = NSApp.mainWindow;
        if (candidate == nil || !candidate.isVisible) candidate = NSApp.keyWindow;
        if (candidate == nil || !candidate.isVisible) {
            for (NSWindow *window in NSApp.windows) {
                if (window.isVisible && (window.styleMask & NSWindowStyleMaskTitled)) {
                    candidate = window;
                    break;
                }
            }
        }
        if (candidate == nil) return;
        // Never touch the traffic lights in a fullscreen Space. Re-laying them out while
        // AppKit is entering/staying fullscreen keeps the title bar stuck visible.
        if ((candidate.styleMask & NSWindowStyleMaskFullScreen) != 0 ||
            (NSApp.presentationOptions & NSApplicationPresentationFullScreen) != 0) return;
        NSButton *closeButton = [candidate standardWindowButton:NSWindowCloseButton];
        NSButton *zoomButton = [candidate standardWindowButton:NSWindowZoomButton];
        if (closeButton == nil || zoomButton == nil || closeButton.isHidden || zoomButton.isHidden) return;
        NSRect closeRect = [closeButton convertRect:closeButton.bounds toView:nil];
        NSRect zoomRect = [zoomButton convertRect:zoomButton.bounds toView:nil];
        CGFloat height = NSHeight(candidate.frame);
        centerFromTop = (float)(height - NSMidY(closeRect));
        band = centerFromTop * 2.0f;
        leadingEdge = (float)NSMaxX(zoomRect);
        found = YES;
    };
    if ([NSThread isMainThread]) {
        read();
    } else {
        // The AWT event thread is not AppKit's main thread. Never block it with
        // dispatch_sync while AppKit is inside a window transition: that deadlocks
        // the window server (for example when leaving fullscreen). Read the title
        // bar asynchronously and give up if the main thread does not answer.
        dispatch_semaphore_t done = dispatch_semaphore_create(0);
        dispatch_async(dispatch_get_main_queue(), ^{
            read();
            dispatch_semaphore_signal(done);
        });
        if (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, 500 * NSEC_PER_MSEC)) != 0) {
            return NULL;
        }
    }
    if (!found) return NULL;
    jfloatArray result = (*env)->NewFloatArray(env, 3);
    if (result == NULL) return NULL;
    jfloat values[3] = { band, leadingEdge, centerFromTop };
    (*env)->SetFloatArrayRegion(env, result, 0, 3, values);
    return result;
}

static NSTimer *gFullscreenChromeTimer = nil;
static NSApplicationPresentationOptions gSavedPresentationOptions = 0;
static BOOL gDidModifyPresentationOptions = NO;
static CFAbsoluteTime gFullscreenStartedAt = 0;

static NSWindow *BChMainWindow(void) {
    NSWindow *candidate = NSApp.mainWindow;
    if (candidate == nil || !candidate.isVisible) candidate = NSApp.keyWindow;
    if (candidate == nil || !candidate.isVisible) {
        for (NSWindow *window in NSApp.windows) {
            if (window.isVisible && (window.styleMask & NSWindowStyleMaskTitled)) {
                candidate = window;
                break;
            }
        }
    }
    return candidate;
}

static BOOL BChIsNativeFullscreen(NSWindow *window) {
    if (window == nil) return NO;
    return (window.styleMask & NSWindowStyleMaskFullScreen) != 0 ||
        (NSApp.presentationOptions & NSApplicationPresentationFullScreen) != 0;
}

// AppKit hosts the fullscreen title bar/toolbar in a separate NSToolbarFullScreenWindow.
// With AWT's transparent full-window content that window can stay visible as a white strip
// at the top of the screen even while the main window is fullscreen. Ordering it out (and
// zeroing alpha) removes the strip; the main window's content already covers that area.
static void BChHideFullScreenToolbarWindows(NSWindow *mainWindow) {
    Class toolbarClass = NSClassFromString(@"NSToolbarFullScreenWindow");
    if (toolbarClass == Nil || mainWindow == nil) return;
    for (NSWindow *window in [NSApp.windows copy]) {
        if (![window isKindOfClass:toolbarClass]) continue;
        NSWindow *original = nil;
        @try {
            original = [window valueForKey:@"originalWindow"];
        } @catch (NSException *exception) {
            original = nil;
        }
        if (original != nil && original != mainWindow) continue;
        window.alphaValue = 0.0;
        window.ignoresMouseEvents = YES;
        [window orderOut:nil];
    }
}

static void BChForceFullscreenFrame(NSWindow *window) {
    if (window == nil) return;
    NSScreen *screen = window.screen ?: [NSScreen mainScreen];
    if (screen != nil && !NSEqualRects(window.frame, screen.frame)) {
        [window setFrame:screen.frame display:YES];
    }
}

static void BChApplyFullscreenChrome(void) {
    NSWindow *candidate = BChMainWindow();
    if (candidate == nil) return;
    BOOL fullscreen = BChIsNativeFullscreen(candidate);
    // AWT's window does not reliably advertise native fullscreen support; make sure AppKit
    // keeps the green button / Space entry as a real fullscreen window.
    if ((candidate.collectionBehavior & NSWindowCollectionBehaviorFullScreenPrimary) == 0) {
        candidate.collectionBehavior |= NSWindowCollectionBehaviorFullScreenPrimary;
    }
    // The AWT transparent title bar can turn back into an opaque white strip during a
    // native fullscreen Space transition. Re-assert transparency and hide the traffic
    // lights while fullscreen so no title-bar band is ever drawn over the player.
    [candidate setTitlebarAppearsTransparent:YES];
    [candidate setTitleVisibility:NSWindowTitleHidden];
    if (@available(macOS 11.0, *)) {
        [candidate setTitlebarSeparatorStyle:NSTitlebarSeparatorStyleNone];
    }
    NSArray<NSButton *> *buttons = @[
        [candidate standardWindowButton:NSWindowCloseButton],
        [candidate standardWindowButton:NSWindowMiniaturizeButton],
        [candidate standardWindowButton:NSWindowZoomButton],
    ];
    for (NSButton *button in buttons) {
        if (button == nil) continue;
        button.hidden = fullscreen;
    }
    if (fullscreen) {
        CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
        if (gFullscreenStartedAt == 0) gFullscreenStartedAt = now;
        if (!gDidModifyPresentationOptions) {
            gSavedPresentationOptions = [NSApp presentationOptions];
            gDidModifyPresentationOptions = YES;
        }
        NSApplicationPresentationOptions options = gSavedPresentationOptions |
            NSApplicationPresentationFullScreen |
            NSApplicationPresentationAutoHideDock |
            NSApplicationPresentationAutoHideMenuBar |
            NSApplicationPresentationAutoHideToolbar;
        if ([NSApp presentationOptions] != options) {
            [NSApp setPresentationOptions:options];
        }
        // AppKit can leave a fullscreen window at the visible frame (below the menu bar)
        // on recent macOS versions. After the Space transition settles, keep the window
        // covering the whole physical screen so it is true fullscreen with no menu bar.
        if (now - gFullscreenStartedAt > 0.40) {
            BChForceFullscreenFrame(candidate);
        }
        BChHideFullScreenToolbarWindows(candidate);
        // AppKit may recreate or re-show the fullscreen toolbar when the pointer touches
        // the top edge, or reset the frame back to the visible frame. Poll only while
        // fullscreen and re-apply the chrome immediately.
        if (gFullscreenChromeTimer == nil || !gFullscreenChromeTimer.valid) {
            gFullscreenChromeTimer = [NSTimer timerWithTimeInterval:0.20 repeats:YES block:^(NSTimer *timer) {
                NSWindow *window = BChMainWindow();
                if (!BChIsNativeFullscreen(window)) {
                    [timer invalidate];
                    gFullscreenChromeTimer = nil;
                    return;
                }
                BChApplyFullscreenChrome();
            }];
            [[NSRunLoop mainRunLoop] addTimer:gFullscreenChromeTimer forMode:NSRunLoopCommonModes];
        }
    } else {
        [gFullscreenChromeTimer invalidate];
        gFullscreenChromeTimer = nil;
        gFullscreenStartedAt = 0;
        if (gDidModifyPresentationOptions) {
            [NSApp setPresentationOptions:gSavedPresentationOptions];
            gSavedPresentationOptions = 0;
            gDidModifyPresentationOptions = NO;
        }
    }
}

JNIEXPORT void JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeSyncFullscreenChrome(
    JNIEnv *env,
    jobject thiz
) {
    (void)env;
    (void)thiz;
    if ([NSThread isMainThread]) {
        BChApplyFullscreenChrome();
    } else {
        dispatch_async(dispatch_get_main_queue(), ^{
            BChApplyFullscreenChrome();
        });
    }
    // AppKit finishes applying the fullscreen style several turns after the request and
    // can reset the title-bar appearance during the transition; re-apply around it.
    for (NSNumber *delay in @[@0.05, @0.25, @0.60, @1.20]) {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(delay.doubleValue * NSEC_PER_SEC)),
                       dispatch_get_main_queue(), ^{
            BChApplyFullscreenChrome();
        });
    }
}

JNIEXPORT void JNICALL Java_com_music_bitchord_desktop_DesktopMacMedia_nativeAnchorTrafficLights(
    JNIEnv *env,
    jobject thiz,
    jfloat centerFromTop
) {
    (void)env;
    (void)thiz;
    void (^apply)(void) = ^{
        NSWindow *candidate = NSApp.mainWindow;
        if (candidate == nil || !candidate.isVisible) candidate = NSApp.keyWindow;
        if (candidate == nil || !candidate.isVisible) {
            for (NSWindow *window in NSApp.windows) {
                if (window.isVisible && (window.styleMask & NSWindowStyleMaskTitled)) {
                    candidate = window;
                    break;
                }
            }
        }
        if (candidate == nil) return;
        if ((candidate.styleMask & NSWindowStyleMaskFullScreen) != 0 ||
            (NSApp.presentationOptions & NSApplicationPresentationFullScreen) != 0) return;
        NSArray<NSButton *> *buttons = @[
            [candidate standardWindowButton:NSWindowCloseButton],
            [candidate standardWindowButton:NSWindowMiniaturizeButton],
            [candidate standardWindowButton:NSWindowZoomButton],
        ];
        CGFloat height = NSHeight(candidate.frame);
        CGFloat targetMidY = height - (CGFloat)centerFromTop;
        for (NSButton *button in buttons) {
            if (button == nil || button.isHidden || button.superview == nil) continue;
            NSRect windowRect = [button convertRect:button.bounds toView:nil];
            windowRect.origin.y = targetMidY - NSHeight(windowRect) / 2.0;
            NSRect superRect = [button.superview convertRect:windowRect fromView:nil];
            [button setFrame:superRect];
        }
    };
    // Fire-and-forget: callers include the AWT UI thread during window resize and
    // fullscreen transitions. Blocking on the AppKit main queue there can deadlock
    // the whole app, so never wait for the layout pass to finish.
    if ([NSThread isMainThread]) apply(); else dispatch_async(dispatch_get_main_queue(), apply);
}
