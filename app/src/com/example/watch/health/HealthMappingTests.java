import io.github.nicosp.watchbridge.app.health.HealthSample;
import io.github.nicosp.watchbridge.app.health.HealthMapping;
import java.util.List;

/** Unit tests for the watch-record -> Health Connect mapping (pure value/unit/
 *  timestamp logic; no device). */
public class HealthMappingTests {
    static int pass=0, fail=0;
    static void ok(String n, boolean c){ if(c){pass++;System.out.println("  PASS "+n);} else {fail++;System.out.println("  FAIL "+n);} }
    static void eq(String n, double g, double e){ ok(n+" (got="+g+" exp="+e+")", g==e); }

    public static void main(String[] a){
        System.out.println("Pedometer -> steps/distance/calories:");
        List<HealthSample> p = HealthMapping.fromPedometer(1000, 2000, 1234, 890.5, 42.0);
        eq("3 samples", p.size(), 3);
        ok("steps mapped",    p.stream().anyMatch(s->s.type==HealthSample.Type.STEPS && s.value==1234));
        ok("distance mapped", p.stream().anyMatch(s->s.type==HealthSample.Type.DISTANCE && s.value==890.5 && s.unit.equals("m")));
        ok("calories mapped", p.stream().anyMatch(s->s.type==HealthSample.Type.ACTIVE_CALORIES && s.unit.equals("kcal")));
        ok("zero steps omitted", HealthMapping.fromPedometer(1,2,0,0,0).isEmpty());

        System.out.println("Health Connect record types:");
        ok("STEPS->StepsRecord", "StepsRecord".equals(new HealthSample(HealthSample.Type.STEPS,0,0,1,"count").healthConnectRecord()));
        ok("HEART_RATE->HeartRateRecord", "HeartRateRecord".equals(HealthMapping.fromHeartRate(5,72).healthConnectRecord()));
        ok("SLEEP->SleepSessionRecord", "SleepSessionRecord".equals(HealthMapping.fromSleep(0,100).healthConnectRecord()));
        ok("STRESS has no HC type", HealthMapping.fromStress(1,30).healthConnectRecord()==null);

        System.out.println("isWritable (Google: skip zero/invalid):");
        ok("valid steps writable", HealthMapping.isWritable(new HealthSample(HealthSample.Type.STEPS,1,2,10,"count")));
        ok("zero HR not writable", !HealthMapping.isWritable(new HealthSample(HealthSample.Type.HEART_RATE,1,1,0,"bpm")));
        ok("stress not writable (no HC type)", !HealthMapping.isWritable(HealthMapping.fromStress(1,30)));
        ok("backwards window not writable", !HealthMapping.isWritable(new HealthSample(HealthSample.Type.STEPS,2,1,10,"count")));
        ok("sleep session writable (value ignored)", HealthMapping.isWritable(HealthMapping.fromSleep(1,100)));
        ok("heart-rate bpm sample", HealthMapping.fromHeartRate(5,72).value==72 && HealthMapping.fromHeartRate(5,72).unit.equals("bpm"));

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail==0?0:1);
    }
}
