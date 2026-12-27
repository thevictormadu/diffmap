package cinema

import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping('/shows')
class ShowController {
    private final BoxOffice office

    ShowController(BoxOffice office) {
        this.office = office
    }

    @PostMapping('/{title}')
    long sell(String title) {
        office.sell(new Show(title: title, price: 900, row: 3))
    }
}
