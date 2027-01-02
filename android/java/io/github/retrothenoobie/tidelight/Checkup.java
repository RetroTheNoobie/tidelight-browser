package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.util.Collections;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Finds out why a page didn't open, one step after another. Only the site itself is asked, and it gets no
 * request for a page. Everything ends when the person leaves.
 */
final class Checkup {
    private static final String[] STEPS = {"Connection of your phone", "Name of the site", "Server of the site", "Encryption"};
    private static final int WAIT = 8000;
    /** For a whole step, as the phone may ask for a name several times. */
    private static final int LONGEST = 20_000;

    private final BrowserActivity browser;
    private final Ui ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout[] rows = new LinearLayout[STEPS.length];
    private final LinearLayout end;
    private final boolean secure;
    private final String host;
    private final int port;

    /** The step that is being done. Only on the main thread. */
    private int now;
    private volatile boolean over;
    private volatile InetAddress[] found = {};
    private volatile Socket socket;

    /** What a step has to say. Done is false when the ones after it make no sense. */
    private static final class Result {
        final boolean done;
        final String text;

        Result(boolean done, String text) {
            this.done = done;
            this.text = text;
        }
    }

    private Checkup(BrowserActivity browser, String[] server) {
        this.browser = browser;
        this.ui = browser.ui;
        this.end = ui.column();
        secure = server[0].equals("1");
        host = server[1];
        port = Integer.parseInt(server[2]);
    }

    static void open(BrowserActivity browser, String url) {
        String[] server = Core.serverOf(url);
        if (server.length == 3) browser.open(new Checkup(browser, server).view());
    }

    private View view() {
        LinearLayout page = browser.panels.page(t("What is wrong?"));
        LinearLayout list = ui.column();
        list.addView(browser.panels.note(t("Only this site is asked:") + " " + host));
        for (int i = 0; i < STEPS.length; i++) {
            rows[i] = ui.row(R.drawable.ic_blank, t(STEPS[i]), t("Waits"), null);
            list.addView(rows[i]);
        }
        end.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16));
        list.addView(end);
        page.addView(ui.scroll(list), Panels.fill());
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                start(0);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                stop();
            }
        });
        return page;
    }

    private void stop() {
        over = true;
        main.removeCallbacksAndMessages(null);
        close();
    }

    /** Waiting ends only with the connection. Not on the main thread, as an encrypted one says goodbye. */
    private void close() {
        Socket open = socket;
        socket = null;
        if (open == null) return;
        new Thread(() -> quietly(open)).start();
    }

    private static void quietly(Socket open) {
        try {
            open.close();
        } catch (IOException | RuntimeException e) {
            // Then it is closed already.
        }
    }

    private void start(int step) {
        if (over) return;
        now = step;
        Ui.note(rows[step], t("Checking…"));
        new Thread(() -> {
            Result result;
            try {
                result = check(step);
            } catch (IOException | RuntimeException e) {
                result = new Result(false, t("This could not be checked."));
            }
            Result said = result;
            main.post(() -> show(step, said));
        }, "checkup").start();
        main.postDelayed(() -> show(step, new Result(false, t("No answer in time."))), LONGEST);
    }

    private void show(int step, Result result) {
        // The time was up, or the page is gone.
        if (over || step != now) return;
        main.removeCallbacksAndMessages(null);
        ImageView icon = (ImageView) rows[step].getChildAt(0);
        icon.setImageResource(result.done ? R.drawable.ic_check : R.drawable.ic_close);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(result.done ? ui.accent : ui.warning));
        Ui.note(rows[step], result.text);
        if (result.done && step + 1 < STEPS.length) {
            start(step + 1);
            return;
        }
        now = STEPS.length;
        for (int i = step + 1; i < STEPS.length; i++) Ui.note(rows[i], t("Not checked"));
        close();
        end.addView(ui.text(t(result.done ? "All of this works now, so the page may open if you try again. If not, the site itself has a problem."
                : "The steps after this one need it, so the check ends here."), 15, ui.text));
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(48));
        place.topMargin = ui.dp(16);
        end.addView(ui.action(t("Try again"), () -> {
            browser.closePanels();
            browser.reloadOrStop();
        }), place);
    }

    // The steps, each on a thread of its own

    private Result check(int step) throws IOException {
        switch (step) {
            case 0:
                return network();
            case 1:
                return name();
            case 2:
                return server();
            default:
                return encryption();
        }
    }

    /** Looks whether any network is up. Asking Android for more needs a permission, which would also tell websites the kind of network. */
    private Result network() throws IOException {
        for (NetworkInterface each : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!each.isUp() || each.isLoopback()) continue;
            for (InetAddress address : Collections.list(each.getInetAddresses())) {
                if (!address.isLinkLocalAddress() && !address.isLoopbackAddress()) return new Result(true, t("Your phone is in a network."));
            }
        }
        return new Result(false, t("Your phone is in no network. Turn on Wi-Fi or mobile data, and turn off airplane mode."));
    }

    private Result name() {
        // Only numbers and colons: an address already.
        boolean number = host.contains(":") || host.matches("[0-9.]+");
        try {
            found = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            return new Result(false, t("The name was not found. It may be mistyped, the site may be gone, or your network doesn't reach the internet."));
        }
        return new Result(true, number ? t("The address is a number, so there is no name to look for.") : t("The name was found:") + " " + found[0].getHostAddress());
    }

    private Result server() {
        boolean refused = false;
        boolean late = false;
        InetAddress[] all = found;
        for (int i = 0; i < Math.min(2, all.length) && !over; i++) {
            Socket next = new Socket();
            socket = next;
            // The page may have been left in between.
            if (over) break;
            try {
                next.connect(new InetSocketAddress(all[i], port), WAIT);
                return new Result(true, t("The server answers."));
            } catch (SocketTimeoutException e) {
                late = true;
            } catch (ConnectException e) {
                refused = true;
            } catch (IOException e) {
                // The next address may do.
            }
            quietly(next);
        }
        return new Result(false, refused ? t("The server refuses the connection. The site may be down for now.")
                : late ? t("The server doesn't answer. It may be down, or your network blocks it.") : t("There is no way to the server from your network."));
    }

    private Result encryption() throws IOException {
        if (!secure) return new Result(true, t("This address uses none. Others on the way can read along."));
        Socket plain = socket;
        if (plain == null) throw new IOException();
        try {
            SSLSocket safe = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, host, port, true);
            safe.setSoTimeout(WAIT);
            safe.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, safe.getSession())) {
                return new Result(false, t("The certificate belongs to another name. Someone may be pretending to be the site, or it is set up wrong."));
            }
            return new Result(true, t("The site proved who it is, and the connection is encrypted."));
        } catch (SocketTimeoutException e) {
            return new Result(false, t("The server didn't finish the encryption in time."));
        } catch (SSLException e) {
            for (Throwable why = e; why != null; why = why.getCause()) {
                if (why instanceof CertificateExpiredException || why instanceof CertificateNotYetValidException) {
                    return new Result(false, t("The certificate is not valid at this time. Check the date and time of your phone; if they are right, the site has to renew it."));
                }
            }
            for (Throwable why = e; why != null; why = why.getCause()) {
                if (why instanceof CertificateException) {
                    return new Result(false, t("The site could not prove who it is: nobody that your phone trusts stands behind its certificate."));
                }
            }
            return new Result(false, t("The server and your phone could not agree on an encryption."));
        } catch (IOException e) {
            return new Result(false, t("The server broke off the connection."));
        }
    }
}
