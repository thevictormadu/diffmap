package garage;

import org.springframework.web.bind.annotation.GetMapping;

public class GarageController {
    private final GarageService service = new GarageService(new MemoryStore());

    @GetMapping("/repair")
    public String repair(String plate) {
        Ticket ticket = service.repair(TextKt.clean(plate));
        GarageService.Companion.report();
        return ticket.getPlate();
    }
}
