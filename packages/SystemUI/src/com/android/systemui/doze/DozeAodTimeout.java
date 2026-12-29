package com.android.systemui.doze;

import static com.android.systemui.doze.DozeMachine.State.DOZE;
import static com.android.systemui.doze.DozeMachine.State.DOZE_AOD;
import static com.android.systemui.doze.DozeMachine.State.DOZE_AOD_PAUSED;
import static com.android.systemui.doze.DozeMachine.State.DOZE_AOD_PAUSING;
import static com.android.systemui.doze.DozeMachine.State.FINISH;

import android.app.AlarmManager;
import android.os.Handler;

import com.android.internal.display.AodTimeoutSettings;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.doze.dagger.DozeScope;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.util.AlarmTimeout;
import com.android.systemui.util.settings.SecureSettings;
import com.android.systemui.util.time.SystemClock;

import java.io.PrintWriter;

import javax.inject.Inject;

@DozeScope
public final class DozeAodTimeout implements DozeMachine.Part {
    private final AlarmTimeout mAlarm;
    private final SecureSettings mSecureSettings;
    private final UserTracker mUserTracker;
    private final SystemClock mClock;

    private DozeMachine mMachine;
    private boolean mStarted;
    private int mUserId;
    private long mDeadlineElapsedRealtime;

    @Inject
    DozeAodTimeout(@Main Handler handler, AlarmManager alarmManager, SecureSettings secureSettings,
            UserTracker userTracker, SystemClock clock) {
        mAlarm = new AlarmTimeout(alarmManager, this::onTimeout, "DozeAodTimeout", handler);
        mSecureSettings = secureSettings;
        mUserTracker = userTracker;
        mClock = clock;
    }

    @Override
    public void setDozeMachine(DozeMachine machine) {
        mMachine = machine;
    }

    @Override
    public void transitionTo(DozeMachine.State oldState, DozeMachine.State newState) {
        if (newState == FINISH) {
            destroy();
        } else if (newState == DOZE_AOD && !mStarted) {
            mStarted = true;
            mUserId = mUserTracker.getUserId();
            int duration = mSecureSettings.getIntForUser(AodTimeoutSettings.KEY, 0, mUserId);
            if (duration > 0 && AodTimeoutSettings.isSupportedDuration(duration)) {
                mDeadlineElapsedRealtime = mClock.elapsedRealtime() + duration;
                mAlarm.schedule(duration, AlarmTimeout.MODE_IGNORE_IF_SCHEDULED);
            }
        }
    }

    boolean isExpired() {
        return mDeadlineElapsedRealtime != 0
                && mClock.elapsedRealtime() >= mDeadlineElapsedRealtime
                && mUserId == mUserTracker.getUserId();
    }

    private void onTimeout() {
        if (!isExpired()) {
            return;
        }
        DozeMachine.State state = mMachine.getState();
        if (state == DOZE_AOD || state == DOZE_AOD_PAUSING || state == DOZE_AOD_PAUSED) {
            mMachine.requestState(DOZE);
        }
    }

    @Override
    public void destroy() {
        mAlarm.cancel();
        mStarted = false;
        mDeadlineElapsedRealtime = 0;
    }

    @Override
    public void dump(PrintWriter pw) {
        pw.println(" aodTimeoutDeadlineElapsedRealtime=" + mDeadlineElapsedRealtime);
        pw.println(" aodTimeoutExpired=" + isExpired());
    }
}
