package android.content.pm;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

public interface IPackageDeleteObserver extends IInterface {
    void packageDeleted(String packageName, int returnCode) throws RemoteException;

    abstract class Stub extends Binder implements IPackageDeleteObserver {
        @Override
        public IBinder asBinder() {
            return this;
        }

        public static IPackageDeleteObserver asInterface(IBinder binder) {
            throw new UnsupportedOperationException();
        }
    }
}
