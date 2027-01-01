package org.koitharu.kotatsu.scrobbling.discord;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import org.json.JSONException;
import org.json.JSONObject;

// This separate test process has only the test APK and the platform on its classpath.
public final class ColdRpcFixture extends Service {
	@Override public IBinder onBind(Intent intent) {
		return new Binder() {
			@Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
					throws RemoteException {
				if (code != 1 || getPackageManager().checkSignatures(Binder.getCallingUid(), Process.myUid())
						!= PackageManager.SIGNATURE_MATCH) return false;
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcService");
				if (data.readLong() != 1444242650067894303L || !"1".equals(data.readString())) return false;
				IBinder callback = data.readStrongBinder();
				if (callback == null) return false;
				deliver(callback, "{\"evt\":\"READY\"}");
				reply.writeNoException();
				reply.writeStrongBinder(connection(callback));
				return true;
			}
		};
	}

	private static IBinder connection(IBinder callback) {
		return new Binder() {
			@Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
					throws RemoteException {
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcConnection");
				if (code == 1) {
					try {
						JSONObject frame = new JSONObject(data.readString());
						if (!"SET_ACTIVITY".equals(frame.getString("cmd"))) return false;
						Object activity = frame.getJSONObject("args").get("activity");
						if (activity != JSONObject.NULL && (!(activity instanceof JSONObject)
								|| !"Sample".equals(((JSONObject) activity).getString("details")))) return false;
						deliver(callback, new JSONObject().put("cmd", "SET_ACTIVITY")
								.put("nonce", frame.getString("nonce"))
								.put("data", activity == JSONObject.NULL ? JSONObject.NULL : new JSONObject()).toString());
					} catch (JSONException invalid) {
						return false;
					}
				} else if (code != 2) return false;
				reply.writeNoException();
				return true;
			}
		};
	}

	private static void deliver(IBinder callback, String message) throws RemoteException {
		Parcel parcel = Parcel.obtain();
		try {
			parcel.writeInterfaceToken("com.discord.socialsdk.rpc.IDiscordRpcCallback");
			parcel.writeString(message);
			callback.transact(1, parcel, null, IBinder.FLAG_ONEWAY);
		} finally {
			parcel.recycle();
		}
	}
}
