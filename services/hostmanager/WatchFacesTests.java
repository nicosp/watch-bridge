import io.github.nicosp.watchbridge.services.WatchFaces;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** The watch's faces: list, order, icons, current (WatchFaces; HOSTMANAGER.md "Watch faces"). */
public class WatchFacesTests {
    static int pass, fail;
    static void ok(String what, boolean c) { if (c) pass++; else fail++; System.out.println((c ? "  PASS " : "  FAIL ") + what); }

    static final String LIST = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ClockList>"
        + "<item><AppName>Info Board</AppName><PackageName>com.samsung.watchface.info</PackageName><ClassName>com.samsung.info</ClassName>"
        + "<ImageFileName>clock_info.png</ImageFileName><SettingFileName>info.xml</SettingFileName><PreLoad>true</PreLoad><AppCategory>clock</AppCategory><ClockType>digital</ClockType></item>"
        + "<item>\n <AppName>Tom &amp; Jerry</AppName>\n <PackageName>org.example.tj</PackageName>\n <ClassName>org.example.tj.Face</ClassName>\n"
        + " <ImageFileName>tj.png</ImageFileName>\n <PreLoad>false</PreLoad>\n <ClockType>analog</ClockType>\n</item>"
        + "<item><AppName></AppName><PackageName>com.example.noname</PackageName><ImageFileName>n.png</ImageFileName></item>"
        + "<item><AppName>Broken</AppName></item></ClockList>";

    public static void main(String[] a) {
        WatchFaces w = new WatchFaces();
        ok("empty: not known, no current", !w.known() && w.list().isEmpty() && w.current() == null);
        ok("three faces read (one without a package skipped)", w.setList(LIST) == 3 && w.known());
        List<WatchFaces.Face> l = w.list();
        ok("list order = the XML's while no order is known", l.get(0).packageName.equals("com.samsung.watchface.info") && l.get(1).packageName.equals("org.example.tj"));
        ok("fields: name, class, image, type, preloaded", l.get(0).name.equals("Info Board") && "com.samsung.info".equals(l.get(0).className)
            && "clock_info.png".equals(l.get(0).imageFile) && "digital".equals(l.get(0).type) && l.get(0).preloaded && !l.get(1).preloaded);
        ok("entities decoded, whitespace trimmed", l.get(1).name.equals("Tom & Jerry") && "org.example.tj.Face".equals(l.get(1).className));
        ok("no name -> the package name", l.get(2).name.equals("com.example.noname"));
        ok("an empty or broken list keeps the old one", w.setList("") == 0 && w.setList("<ClockList/>") == 0 && w.list().size() == 3);

        ok("order read", w.setOrder("<ClocksOrder><Items><PackageName>org.example.tj</PackageName><PackageName>com.samsung.watchface.info</PackageName></Items>"
            + "<HiddenItems><PackageName>com.example.noname</PackageName></HiddenItems></ClocksOrder>") == 2);
        l = w.list();
        ok("list follows the watch's order; hidden faces left out", l.size() == 2 && l.get(0).packageName.equals("org.example.tj") && l.get(1).packageName.equals("com.samsung.watchface.info"));
        w.setOrder("<Items><PackageName>com.samsung.watchface.info</PackageName><PackageName>gone.face</PackageName></Items>");
        l = w.list();
        ok("unordered faces come last; unknown ordered names skipped", l.size() == 3 && l.get(0).packageName.equals("com.samsung.watchface.info") && l.get(2).packageName.equals("com.example.noname"));

        byte[] png = { (byte) 0x89, 'P', 'N', 'G' };
        String b64 = Base64.getEncoder().encodeToString(png);
        ok("icons: only the faces' are kept", w.addIcons(List.of("clock_info.png", "app_icon.png", "tj.png"), List.of(b64, b64, "!!bad!!")) == 1);
        ok("icon by face; bad base64 ignored", Arrays.equals(w.icon(w.list().get(0)), png) && w.icon(w.list().get(1)) == null);
        ok("mismatched arrays / nulls don't throw", w.addIcons(List.of("x"), List.of()) == 0 && w.addIcons(null, null) == 0);

        w.setCurrent("org.example.tj");
        ok("current set", "org.example.tj".equals(w.current()));
        w.setCurrent(""); w.setCurrent(null);
        ok("empty current ignored", "org.example.tj".equals(w.current()));

        // changes from the phone: remove, reorder
        ok("removable: installed, not showing; not preinstalled, showing or unknown", w.removable("com.example.noname")
            && !w.removable("com.samsung.watchface.info") && !w.removable("org.example.tj") && !w.removable("nope") && !w.removable(null));
        List<String> mv = w.moved("com.example.noname", -1);
        ok("moved up one", mv != null && mv.equals(List.of("com.samsung.watchface.info", "com.example.noname", "org.example.tj")));
        ok("can't move past either end, or an unknown face", w.moved("com.samsung.watchface.info", -1) == null && w.moved("com.example.noname", 1) == null && w.moved("x", 1) == null);
        String ox = w.applyOrder(mv);
        ok("applyOrder: Samsung's order file", ox != null && ox.contains("<Order><TotalCount>3</TotalCount><Items><PackageName>com.samsung.watchface.info</PackageName><PackageName>com.example.noname</PackageName>")
            && ox.contains("<HiddenItems></HiddenItems></Order>"));
        ok("applyOrder: the list follows", w.list().get(1).packageName.equals("com.example.noname"));
        ok("applyOrder refuses a list that isn't the faces", w.applyOrder(List.of("com.example.noname")) == null && w.applyOrder(List.of("a", "b", "c")) == null && w.applyOrder(null) == null);
        WatchFaces h = new WatchFaces(); h.setList(LIST);
        h.setOrder("<Items><PackageName>org.example.tj</PackageName><PackageName>com.samsung.watchface.info</PackageName></Items><HiddenItems><PackageName>com.example.noname</PackageName></HiddenItems>");
        String hx = h.applyOrder(List.of("com.samsung.watchface.info", "org.example.tj"));
        ok("applyOrder keeps hidden faces hidden", hx != null && hx.contains("<TotalCount>3</TotalCount>") && hx.contains("<HiddenItems><PackageName>com.example.noname</PackageName></HiddenItems>") && h.list().size() == 2);

        // save and restore
        WatchFaces r = new WatchFaces();
        r.restore(w.listXml(), w.orderXml(), w.current(), w.icons());
        ok("restore: same faces, order, current, icons", r.list().toString().equals(w.list().toString()) && "org.example.tj".equals(r.current())
            && Arrays.equals(r.icon(r.list().get(0)), png) && r.list().get(2).name.equals("Tom & Jerry") && r.list().get(0).preloaded && "digital".equals(r.list().get(0).type));

        w.remove("com.example.noname");
        ok("remove: gone from the list and the order", w.list().size() == 2 && !w.removable("com.example.noname") && !w.orderXml().contains("noname"));

        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
