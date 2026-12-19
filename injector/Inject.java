import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;
import java.io.File;

/** Attaches SoloAssist.jar to the running Necesse process. Usage: Inject <path to SoloAssist.jar> [load|unload|reload] */
public class Inject {
    public static void main(String[] args) throws Exception {
        String jar = new File(args[0]).getAbsolutePath();
        for (VirtualMachineDescriptor d : VirtualMachine.list()) {
            String name = d.displayName();
            if (name == null || !name.contains("Necesse.jar")) continue;
            VirtualMachine vm = VirtualMachine.attach(d);
            try {
                vm.loadAgent(jar, args.length > 1 ? args[1] : null);
            } finally {
                vm.detach();
            }
            System.out.println("Solo Assist injetado no Necesse (pid " + d.id() + ")");
            return;
        }
        System.err.println("Necesse nao esta aberto.");
        System.exit(2);
    }
}
