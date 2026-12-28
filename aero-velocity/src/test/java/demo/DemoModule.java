package demo;

import com.aelion.aero.module.AeroModule;
import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModuleText;
import com.aelion.aero.module.velocity.VelocityModuleContext;
import java.util.List;

/** Module for VelocityContextTest. It lives outside Aero's packages, like a real one. */
public final class DemoModule implements AeroModule<VelocityModuleContext> {

    @Override
    public void enable(VelocityModuleContext context) {
        context.onServerSwitch(move -> {
            if (move.to().equals("broken")) {
                throw new IllegalStateException("broken");
            }
            if (!move.startedByAero() && move.to().equals("locked")) {
                move.cancel();
            }
        });
        context.registerCommand(ModuleCommand.named("demo")
                .aliases("taken", "d")
                .permission("demo.use")
                .completer((sender, args) -> List.of("one", "two"))
                .handler((sender, args) -> sender.send(ModuleText.of("§aHello ").append(sender.name()))));
    }
}
