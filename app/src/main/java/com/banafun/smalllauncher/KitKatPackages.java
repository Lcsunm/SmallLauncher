package com.banafun.smalllauncher;

import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.File;
import java.lang.reflect.Proxy;

/** KitKat predates PackageInstaller.Session. The system still checks the caller's UID and permissions. */
final class KitKatPackages {
    interface Result {
        void complete(int code);
    }

    private static final int INSTALL_REPLACE_EXISTING = 2;

    static void install(PackageManager pm, File apk, boolean update, String installer, Result result)
            throws ReflectiveOperationException {
        Class<?> observer = Class.forName("android.content.pm.IPackageInstallObserver");
        PackageManager.class.getMethod("installPackage", Uri.class, observer, int.class, String.class)
                .invoke(pm, Uri.fromFile(apk), callback(observer, result),
                        update ? INSTALL_REPLACE_EXISTING : 0, installer);
    }

    static void uninstall(PackageManager pm, String name, Result result)
            throws ReflectiveOperationException {
        Class<?> observer = Class.forName("android.content.pm.IPackageDeleteObserver");
        PackageManager.class.getMethod("deletePackage", String.class, observer, int.class)
                .invoke(pm, name, callback(observer, result), 0);
    }

    // Both API 19 observers have one callback with the same (packageName, resultCode) payload.
    private static Object callback(Class<?> type, Result result) {
        String descriptor = type.getName();
        Binder binder = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (code != IBinder.FIRST_CALL_TRANSACTION) {
                    return super.onTransact(code, data, reply, flags);
                }
                data.enforceInterface(descriptor);
                data.readString();
                result.complete(data.readInt());
                if (reply != null) reply.writeNoException();
                return true;
            }
        };
        binder.attachInterface(null, descriptor);
        return Proxy.newProxyInstance(KitKatPackages.class.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "asBinder": return binder;
                        case "packageInstalled":
                        case "packageDeleted":
                            result.complete((Integer) args[1]);
                            return null;
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == args[0];
                        case "toString": return descriptor;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private KitKatPackages() {}
}
